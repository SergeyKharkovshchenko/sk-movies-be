package com.moviesApp.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.moviesApp.entities.KgBuild;
import com.moviesApp.entities.KgBuildChunk;
import com.moviesApp.messaging.KgBuildPublisher;
import com.moviesApp.messaging.KgChunkJob;
import com.moviesApp.rag.EntityExtractorService;
import com.moviesApp.rag.EntityExtractorService.ExtractionResult;
import com.moviesApp.rag.EntityExtractorService.Triple;
import com.moviesApp.repositories.KgBuildChunkRepository;
import com.moviesApp.repositories.KgBuildRepository;
import com.moviesApp.service.ModelReconciler.Plan;
import io.micrometer.core.instrument.MeterRegistry;
import org.neo4j.driver.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.moviesApp.service.OntologyRules.listOf;
import static com.moviesApp.service.OntologyRules.str;

/**
 * The Build stage as a queue. {@link #start} prepares the build (checks, vocabulary, chunk nodes, one
 * kg_build_chunk row per chunk) and publishes one message per chunk. {@link #processChunk} is the
 * consumer: LLM extraction plus the Neo4j writes for one chunk, with retry and a parking queue.
 * The consumer that finishes the last chunk publishes the finalize message, and {@link #finalizeBuild}
 * embeds, reconciles and publishes the ontology. The progress stream ({@link #stream}) only reads
 * kg_build, so closing the browser does not touch the build.
 */
@Service
public class KgBuildService {

    private static final Logger log = LoggerFactory.getLogger(KgBuildService.class);

    /** Tries per chunk, counting the first. */
    static final int MAX_ATTEMPTS = 3;

    private static final Set<String> ACTIVE = Set.of(KgBuild.PREPARING, KgBuild.EXTRACTING, KgBuild.FINALIZING);
    /** A build that has not moved for this long is treated as crashed and no longer blocks a new one. */
    private static final Duration STALE_AFTER = Duration.ofMinutes(30);
    private static final long STREAM_MAX_MS = 14 * 60_000L;
    private static final long STREAM_POLL_MS = 1_000L;
    private static final int MAX_ERROR_CHARS = 2_000;

    private static final TypeReference<List<List<String>>> TRIPLES = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> ITEMS = new TypeReference<>() {};

    /** What every chunk job of a build needs, read once per build and kept briefly. */
    record Ctx(Map<String, Object> vocabulary, Map<String, Object> ontology, List<String> forms, List<String> allowed) {}

    private final KgBuildRepository builds;
    private final KgBuildChunkRepository chunks;
    private final OntologyDraftService drafts;
    private final KnowledgeService knowledge;
    private final OntologyGraphWriter writer;
    private final EntityExtractorService extractor;
    private final KgBuildPublisher publisher;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;

    private final Cache<String, Ctx> contexts = Caffeine.newBuilder()
            .maximumSize(20).expireAfterWrite(Duration.ofMinutes(30)).build();

    public KgBuildService(KgBuildRepository builds, KgBuildChunkRepository chunks, OntologyDraftService drafts,
                          KnowledgeService knowledge, OntologyGraphWriter writer, EntityExtractorService extractor,
                          KgBuildPublisher publisher, ObjectMapper mapper, MeterRegistry meters) {
        this.builds = builds;
        this.chunks = chunks;
        this.drafts = drafts;
        this.knowledge = knowledge;
        this.writer = writer;
        this.extractor = extractor;
        this.publisher = publisher;
        this.mapper = mapper;
        this.meters = meters;
    }

    // ── Start: checks, vocabulary, chunk nodes, one message per chunk ─────────

    /** Returns the new build id, or null when the request was refused (the reason was sent on the emitter). */
    public String start(String label, boolean replace, SseEmitter emitter) throws Exception {
        Map<OntologyStage, Map<String, Object>> approved = drafts.approvedPayloads(label);
        for (OntologyStage needed : List.of(OntologyStage.SOURCE, OntologyStage.VOCABULARY, OntologyStage.METADATA,
                OntologyStage.TAXONOMY, OntologyStage.ONTOLOGY)) {
            if (!approved.containsKey(needed)) {
                return refuse(emitter, "error", Map.of("message", "Approve the " + needed.key() + " stage first."));
            }
        }
        if (builds.existsByLabelAndStatusInAndUpdatedAtAfter(label, ACTIVE, Instant.now().minus(STALE_AFTER))) {
            return refuse(emitter, "error", Map.of("message",
                    "A build of this knowledge base is already running. Follow it in the build monitor."));
        }
        long existing = knowledge.countNodes(label);
        if (existing > 0 && !replace) {
            return refuse(emitter, "already_exists", Map.of("label", label, "nodes", existing,
                    "message", "This knowledge base already has a graph. Run again with replace to rebuild it."));
        }
        if (existing > 0) knowledge.delete(label);

        String sourceKind = OntologyProposalService.isCsv(approved.get(OntologyStage.SOURCE)) ? "csv" : "text";
        String id = builds.save(new KgBuild(UUID.randomUUID().toString(), label, replace, sourceKind)).getId();
        emit(emitter, "build_started", Map.of("buildId", id, "label", label));
        try {
            prepare(id, label, approved, emitter);
        } catch (Exception e) {
            builds.fail(id, errorText(e), Instant.now());
            throw e;
        }
        return id;
    }

    private void prepare(String id, String label, Map<OntologyStage, Map<String, Object>> approved,
                         SseEmitter emitter) throws Exception {
        Map<String, Object> source = approved.get(OntologyStage.SOURCE);
        Map<String, Object> vocabulary = approved.get(OntologyStage.VOCABULARY);

        if (OntologyProposalService.isCsv(source)) {
            emit(emitter, "stage_start", Map.of("stage", "csv_import"));
            List<Map<String, String>> files = new ArrayList<>();
            for (Map<String, Object> f : listOf(source, "files")) {
                files.add(Map.of("name", str(f, "name"), "content", f.get("content") == null ? "" : String.valueOf(f.get("content"))));
            }
            Map<String, Object> imported = knowledge.importCsv(label, files);
            emit(emitter, "csv_imported", Map.of(
                    "entityRows", imported.getOrDefault("entityRows", 0),
                    "relationshipsCreated", imported.getOrDefault("relationshipsCreated", 0)));
            queueFinalize(id);
            return;
        }

        emit(emitter, "stage_start", Map.of("stage", "vocabulary"));
        writer.upsertTerms(label, listOf(vocabulary, "terms"), "vocabulary");
        emit(emitter, "terms_written", Map.of("count", listOf(vocabulary, "terms").size()));

        List<Map<String, Object>> sections = listOf(vocabulary, "sections");
        if (sections.isEmpty() && !str(source, "text").isEmpty()) {
            sections = List.of(Map.of("title", label, "text", str(source, "text")));
        }

        List<KgBuildChunk> rows = new ArrayList<>();
        for (int si = 0; si < sections.size(); si++) {
            Map<String, Object> sec = sections.get(si);
            String title = str(sec, "title").isEmpty() ? "section_" + (si + 1) : str(sec, "title");
            String text = str(sec, "text");
            String forEntity = OntologyRules.resolve(vocabulary, str(sec, "forEntity"));
            emit(emitter, "section_start", Map.of("section", title, "index", si + 1, "total", sections.size()));
            try (Session session = knowledge.openSession()) {
                knowledge.createSectionSubNode(title, forEntity == null ? "" : forEntity,
                        str(sec, "sectionRelationship").isEmpty() ? "HAS_INFO" : str(sec, "sectionRelationship"),
                        label, text, session);
            }
            if (text.isBlank()) continue;
            List<String> parts = knowledge.chunk(text);
            try (Session session = knowledge.openSession()) {
                for (int ci = 0; ci < parts.size(); ci++) {
                    String chunkId = knowledge.storeChunkNode(parts.get(ci), ci, title, label, session);
                    rows.add(new KgBuildChunk(id, si, ci, title, chunkId, parts.get(ci)));
                }
            }
        }

        if (rows.isEmpty()) {
            queueFinalize(id);
            return;
        }
        chunks.saveAll(rows);
        builds.startExtracting(id, rows.size(), Instant.now());
        for (KgBuildChunk r : rows) {
            publisher.extract(new KgChunkJob(id, r.getSectionIndex(), r.getChunkIndex()));
        }
        log.info("[kg-build] {} '{}' queued {} chunks", id, label, rows.size());
    }

    private void queueFinalize(String id) {
        if (builds.finalizeWithoutChunks(id, Instant.now()) == 1) publisher.finalizeBuild(id);
    }

    // ── Consumer: one chunk ───────────────────────────────────────────────────

    /**
     * Extracts one chunk and writes its accepted triples to Neo4j (MERGE, so a repeat is harmless).
     * A failure goes to the retry queue until MAX_ATTEMPTS, then the chunk is marked FAILED and the job
     * is parked. Either way the build keeps going: it finishes when every chunk is DONE or FAILED.
     */
    public void processChunk(KgChunkJob job) {
        KgBuildChunk row = chunks.findByBuildIdAndSectionIndexAndChunkIndex(job.buildId(), job.section(), job.chunk())
                .orElse(null);
        KgBuild build = builds.findById(job.buildId()).orElse(null);
        if (row == null || build == null) {
            log.warn("[kg-build] dropping job for unknown chunk {}", job);
            return;
        }
        if (chunks.claimAttempt(row.getId(), Instant.now()) == 0) {
            return; // already DONE or FAILED: a duplicate or redelivered message
        }
        int attempt = row.getAttempts() + 1;
        try {
            Ctx ctx = context(build);
            ExtractionResult extracted = extractor.extract(row.getChunkText(), ctx.forms(), ctx.allowed());

            Set<List<String>> accepted = new LinkedHashSet<>();
            List<Map<String, Object>> rejected = new ArrayList<>();
            for (Triple t : extracted.triples()) {
                OntologyPopulationService.Decision d = OntologyPopulationService.decide(t, ctx.vocabulary(), ctx.ontology());
                String evidence = extracted.evidence().getOrDefault(ExtractionResult.evidenceKey(t), "");
                if (d.accepted()) {
                    if (accepted.add(List.of(d.subject(), d.predicate(), d.object()))) {
                        writer.storeTriple(build.getLabel(), d.subject(), d.predicate(), d.object(), evidence,
                                row.getSectionTitle(), row.getChunkId());
                    }
                } else {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("subject", t.subject());
                    item.put("predicate", t.predicate());
                    item.put("object", t.object());
                    item.put("evidence", evidence);
                    item.put("section", row.getSectionTitle());
                    item.put("reason", d.reason());
                    rejected.add(item);
                }
            }
            if (chunks.markDone(row.getId(), json(accepted), json(rejected), Instant.now()) == 1) {
                builds.chunkDone(build.getId(), accepted.size(), rejected.size(), Instant.now());
                count("done");
            }
        } catch (Exception e) {
            handleFailure(job, row, attempt, e);
        }
        finishIfComplete(build.getId());
    }

    private void handleFailure(KgChunkJob job, KgBuildChunk row, int attempt, Exception e) {
        String reason = errorText(e);
        if (attempt < MAX_ATTEMPTS) {
            log.warn("[kg-build] chunk {} attempt {}/{} failed, retrying later: {}", job, attempt, MAX_ATTEMPTS, reason);
            publisher.extractLater(job);
            count("retried");
            return;
        }
        log.error("[kg-build] chunk {} failed for good after {} attempts: {}", job, attempt, reason, e);
        if (chunks.markFailed(row.getId(), reason, Instant.now()) == 1) {
            builds.chunkFailed(job.buildId(), Instant.now());
            count("failed");
        }
        publisher.park(job);
    }

    /** Exactly one caller wins the claim and publishes the finalize message. */
    private void finishIfComplete(String buildId) {
        try {
            if (builds.claimFinalize(buildId, Instant.now()) == 1) publisher.finalizeBuild(buildId);
        } catch (Exception e) {
            // The build now says FINALIZING with no message behind it; resume() publishes it again.
            log.error("[kg-build] {} could not publish finalize: {}", buildId, e.getMessage(), e);
        }
    }

    // ── Consumer: finish the build ────────────────────────────────────────────

    public void finalizeBuild(String buildId) {
        KgBuild build = builds.findById(buildId).orElse(null);
        if (build == null || build.isTerminal()) return; // gone, or a repeated message
        try {
            doFinalize(build);
        } catch (Exception e) {
            builds.fail(buildId, errorText(e), Instant.now());
            log.error("[kg-build] {} finalize failed: {}", buildId, e.getMessage(), e);
            throw new AmqpRejectAndDontRequeueException("finalize failed for " + buildId, e);
        } finally {
            contexts.invalidate(buildId);
        }
    }

    private void doFinalize(KgBuild build) throws Exception {
        String label = build.getLabel();
        Map<OntologyStage, Map<String, Object>> approved = drafts.approvedPayloads(label);
        Map<String, Object> vocabulary = approved.get(OntologyStage.VOCABULARY);
        Map<String, Object> ontology = approved.get(OntologyStage.ONTOLOGY);

        Map<Integer, List<KgBuildChunk>> bySection = new LinkedHashMap<>();
        for (KgBuildChunk c : chunks.findByBuildIdOrderBySectionIndexAscChunkIndexAsc(build.getId())) {
            bySection.computeIfAbsent(c.getSectionIndex(), k -> new ArrayList<>()).add(c);
        }

        Set<List<String>> distinct = new LinkedHashSet<>();
        List<Map<String, Object>> rejected = new ArrayList<>();
        List<Map<String, Object>> sectionSummaries = new ArrayList<>();
        int position = 0;
        for (List<KgBuildChunk> group : bySection.values()) {
            String title = group.get(0).getSectionTitle();
            Set<String> entities = new LinkedHashSet<>();
            List<String> chunkIds = new ArrayList<>();
            List<String> texts = new ArrayList<>();
            int sectionTriples = 0;
            for (KgBuildChunk c : group) {
                chunkIds.add(c.getChunkId());
                texts.add(c.getChunkText());
                if (!KgBuildChunk.DONE.equals(c.getStatus())) continue;
                for (List<String> t : readTriples(c.getAcceptedJson())) {
                    entities.add(t.get(0));
                    entities.add(t.get(2));
                    if (distinct.add(t)) sectionTriples++;
                }
                rejected.addAll(readItems(c.getRejectedJson()));
            }
            int embedded = knowledge.embedSectionArtifacts(label, title, List.copyOf(entities), chunkIds, texts);
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("section", title);
            s.put("index", ++position);
            s.put("total", bySection.size());
            s.put("triples", sectionTriples);
            s.put("embedded", embedded);
            sectionSummaries.add(s);
        }

        Plan plan = ModelReconciler.plan(writer.snapshot(label), vocabulary, approved.get(OntologyStage.TAXONOMY),
                ontology, approved.get(OntologyStage.METADATA));
        Map<String, Object> counts = writer.apply(label, plan);
        for (ModelReconciler.EdgeRemoval r : plan.deleteEdges()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("subject", r.edge().from());
            item.put("predicate", r.edge().type());
            item.put("object", r.edge().to());
            item.put("reason", r.reason());
            rejected.add(item);
        }

        knowledge.inferHierarchyRelationships(label);
        knowledge.embedInferredCategorySentences(label);
        writer.publishOntology(label, ontology);
        knowledge.mirror(label);

        KgBuild latest = builds.findById(build.getId()).orElse(build);
        int failed = latest.getFailedChunks();
        long nodes = knowledge.countNodes(label);

        Map<String, Object> populationDraft = new LinkedHashMap<>();
        populationDraft.put("finishedAt", Instant.now().toString());
        populationDraft.put("buildId", build.getId());
        populationDraft.put("accepted", distinct.size());
        populationDraft.put("rejected", rejected);
        populationDraft.put("reconcile", counts);
        populationDraft.put("failedChunks", failed);
        drafts.save(label, OntologyStage.POPULATION, populationDraft);
        if (failed == 0) drafts.approve(label, OntologyStage.POPULATION);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sections", sectionSummaries);
        summary.put("reconcile", counts);
        summary.put("rejectedList", rejected);
        summary.put("failedChunks", failed);
        summary.put("nodes", nodes);
        builds.finish(build.getId(), failed == 0 ? KgBuild.DONE : KgBuild.DONE_WITH_ERRORS,
                distinct.size(), rejected.size(), json(summary), Instant.now());
        log.info("[kg-build] {} '{}' finished: {} triples, {} rejected, {} failed chunks",
                build.getId(), label, distinct.size(), rejected.size(), failed);
    }

    // ── Monitor ───────────────────────────────────────────────────────────────

    public List<Map<String, Object>> list(String label) {
        List<KgBuild> found = label == null || label.isBlank()
                ? builds.findTop20ByOrderByCreatedAtDesc() : builds.findTop20ByLabelOrderByCreatedAtDesc(label);
        List<Map<String, Object>> out = new ArrayList<>();
        for (KgBuild b : found) out.add(view(b));
        return out;
    }

    /** The build, its progress, and the chunks that failed with their last error. */
    public Map<String, Object> describe(String buildId) {
        KgBuild b = builds.findById(buildId).orElseThrow(() -> new IllegalArgumentException("unknown build " + buildId));
        Map<String, Object> out = view(b);
        List<Map<String, Object>> failed = new ArrayList<>();
        for (KgBuildChunk c : chunks.findByBuildIdAndStatusOrderBySectionIndexAscChunkIndexAsc(buildId, KgBuildChunk.FAILED)) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("section", c.getSectionTitle());
            f.put("chunk", c.getChunkIndex() + 1);
            f.put("attempts", c.getAttempts());
            f.put("error", c.getErrorMessage());
            failed.add(f);
        }
        out.put("failedChunkList", failed);
        return out;
    }

    /**
     * One entry per message on the extract queue (a chunk of the build), in section and chunk order,
     * with its own status: PENDING (queued, or waiting for a retry when attempts &gt; 0), DONE or FAILED.
     */
    public List<Map<String, Object>> chunkMessages(String buildId) {
        if (!builds.existsById(buildId)) throw new IllegalArgumentException("unknown build " + buildId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (KgBuildChunk c : chunks.findByBuildIdOrderBySectionIndexAscChunkIndexAsc(buildId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("section", c.getSectionTitle());
            m.put("sectionIndex", c.getSectionIndex() + 1);
            m.put("chunk", c.getChunkIndex() + 1);
            m.put("status", c.getStatus());
            m.put("attempts", c.getAttempts());
            m.put("maxAttempts", MAX_ATTEMPTS);
            m.put("accepted", readTriples(c.getAcceptedJson()).size());
            m.put("rejected", readItems(c.getRejectedJson()).size());
            m.put("error", c.getErrorMessage());
            m.put("updatedAt", c.getUpdatedAt());
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> view(KgBuild b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.getId());
        m.put("label", b.getLabel());
        m.put("status", b.getStatus());
        m.put("sourceKind", b.getSourceKind());
        m.put("totalChunks", b.getTotalChunks());
        m.put("doneChunks", b.getDoneChunks());
        m.put("failedChunks", b.getFailedChunks());
        m.put("pendingChunks", Math.max(0, b.getTotalChunks() - b.getDoneChunks() - b.getFailedChunks()));
        m.put("percent", b.getTotalChunks() == 0 ? (b.isTerminal() ? 100
                : 0) : (b.getDoneChunks() + b.getFailedChunks()) * 100 / b.getTotalChunks());
        m.put("acceptedTriples", b.getAcceptedTriples());
        m.put("rejectedTriples", b.getRejectedTriples());
        m.put("error", b.getErrorMessage());
        m.put("createdAt", b.getCreatedAt());
        m.put("updatedAt", b.getUpdatedAt());
        m.put("finishedAt", b.getFinishedAt());
        return m;
    }

    // ── Recovery ──────────────────────────────────────────────────────────────

    /**
     * Pushes a stuck build forward: republishes every PENDING chunk (a duplicate of a message that is
     * still queued is harmless, the chunk is only counted once) and, if all chunks are already
     * finished, the finalize message.
     */
    public Map<String, Object> resume(String buildId) {
        KgBuild b = builds.findById(buildId).orElseThrow(() -> new IllegalArgumentException("unknown build " + buildId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", buildId);
        out.put("republishedChunks", 0);
        if (b.isTerminal()) {
            out.put("message", "The build already finished (" + b.getStatus() + ").");
            return out;
        }
        if (KgBuild.PREPARING.equals(b.getStatus())) {
            out.put("message", "The build is still being prepared; run it again with replace if it is stuck.");
            return out;
        }
        if (KgBuild.FINALIZING.equals(b.getStatus())) {
            publisher.finalizeBuild(buildId);
            out.put("message", "Finalize message published again.");
            return out;
        }
        int n = 0;
        for (KgBuildChunk c : chunks.findByBuildIdAndStatusOrderBySectionIndexAscChunkIndexAsc(buildId, KgBuildChunk.PENDING)) {
            publisher.extract(new KgChunkJob(buildId, c.getSectionIndex(), c.getChunkIndex()));
            n++;
        }
        builds.touch(buildId, Instant.now());
        finishIfComplete(buildId);
        out.put("republishedChunks", n);
        out.put("message", n + " pending chunks published again.");
        return out;
    }

    /** Gives chunks that ran out of attempts a fresh budget. The build finishes again when they are done. */
    public Map<String, Object> retryFailed(String buildId) {
        KgBuild b = builds.findById(buildId).orElseThrow(() -> new IllegalArgumentException("unknown build " + buildId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", buildId);
        if (!KgBuild.DONE_WITH_ERRORS.equals(b.getStatus())) {
            out.put("requeued", 0);
            out.put("message", "Only a build that finished with errors can retry its failed chunks (status is "
                    + b.getStatus() + ").");
            return out;
        }
        int n = chunks.resetFailed(buildId, Instant.now());
        if (n > 0) builds.reopenFailed(buildId, n, Instant.now());
        for (KgBuildChunk c : chunks.findByBuildIdAndStatusOrderBySectionIndexAscChunkIndexAsc(buildId, KgBuildChunk.PENDING)) {
            publisher.extract(new KgChunkJob(buildId, c.getSectionIndex(), c.getChunkIndex()));
        }
        out.put("requeued", n);
        return out;
    }

    // ── Progress stream (reads the table only) ────────────────────────────────

    /** Streams an existing build to a new emitter from a worker thread (the controller returns at once). */
    public void attach(String buildId, SseEmitter emitter) {
        knowledge.executor().submit(() -> {
            emit(emitter, "build_started", Map.of("buildId", buildId));
            stream(buildId, emitter);
        });
    }

    /** Emits progress until the build ends, then the same closing events the old in-process build sent. */
    public void stream(String buildId, SseEmitter emitter) {
        String last = "";
        long deadline = System.currentTimeMillis() + STREAM_MAX_MS;
        while (System.currentTimeMillis() < deadline) {
            KgBuild b = builds.findById(buildId).orElse(null);
            if (b == null) {
                emit(emitter, "error", Map.of("message", "unknown build " + buildId));
                complete(emitter);
                return;
            }
            String sig = b.getStatus() + ":" + b.getDoneChunks() + ":" + b.getFailedChunks();
            if (!sig.equals(last)) {
                last = sig;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("buildId", b.getId());
                p.put("status", b.getStatus());
                p.put("done", b.getDoneChunks());
                p.put("failed", b.getFailedChunks());
                p.put("total", b.getTotalChunks());
                p.put("accepted", b.getAcceptedTriples());
                if (!emit(emitter, "extract_progress", p)) return; // browser gone; the build carries on
            }
            if (b.isTerminal()) {
                sendResult(b, emitter);
                complete(emitter);
                return;
            }
            try {
                Thread.sleep(STREAM_POLL_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        emit(emitter, "build_running", Map.of("buildId", buildId,
                "message", "The build is still running. Follow it in the build monitor."));
        complete(emitter);
    }

    private void sendResult(KgBuild b, SseEmitter emitter) {
        if (KgBuild.FAILED.equals(b.getStatus())) {
            emit(emitter, "error", Map.of("message", b.getErrorMessage() == null ? "Build failed" : b.getErrorMessage(),
                    "buildId", b.getId()));
            return;
        }
        Map<String, Object> summary = b.getSummaryJson() == null ? Map.of() : read(b.getSummaryJson());
        for (Object s : listOf(summary, "sections")) emit(emitter, "section_done", s);
        Object reconcile = summary.get("reconcile");
        if (reconcile != null) emit(emitter, "reconciled", reconcile);
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("label", b.getLabel());
        done.put("buildId", b.getId());
        done.put("nodes", summary.getOrDefault("nodes", 0));
        done.put("accepted", b.getAcceptedTriples());
        done.put("rejected", b.getRejectedTriples());
        done.put("rejectedList", summary.getOrDefault("rejectedList", List.of()));
        done.put("failedChunks", b.getFailedChunks());
        emit(emitter, "complete", done);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Ctx context(KgBuild build) {
        return contexts.get(build.getId(), id -> {
            Map<OntologyStage, Map<String, Object>> approved = drafts.approvedPayloads(build.getLabel());
            Map<String, Object> vocabulary = approved.get(OntologyStage.VOCABULARY);
            Map<String, Object> ontology = approved.get(OntologyStage.ONTOLOGY);
            return new Ctx(vocabulary, ontology, OntologyPopulationService.surfaceForms(vocabulary),
                    OntologyPopulationService.allowedRelations(ontology));
        });
    }

    private String refuse(SseEmitter emitter, String event, Object data) {
        emit(emitter, event, data);
        complete(emitter);
        return null;
    }

    private boolean emit(SseEmitter emitter, String event, Object data) {
        if (emitter == null) return false;
        try {
            knowledge.send(emitter, event, data);
            return true;
        } catch (Exception e) {
            return false; // client gone or emitter already completed
        }
    }

    private void complete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) { /* already completed */ }
    }

    private void count(String result) {
        meters.counter("kg.build.chunks", "result", result).increment();
    }

    private static String errorText(Throwable e) {
        String m = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return m.length() > MAX_ERROR_CHARS ? m.substring(0, MAX_ERROR_CHARS) : m;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> read(String text) {
        try {
            return mapper.readValue(text, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<List<String>> readTriples(String text) {
        try {
            return text == null ? List.of() : mapper.readValue(text, TRIPLES);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Map<String, Object>> readItems(String text) {
        try {
            return text == null ? List.of() : mapper.readValue(text, ITEMS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
