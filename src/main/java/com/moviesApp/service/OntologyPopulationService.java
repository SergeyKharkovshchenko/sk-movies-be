package com.moviesApp.service;

import com.moviesApp.rag.EntityExtractorService.Triple;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.moviesApp.service.OntologyRules.listOf;
import static com.moviesApp.service.OntologyRules.str;

/**
 * Entry point of the Build stage plus the rules it shares with the queue consumers. Text: the LLM
 * extracts triples under the strict ontology, and each one is checked again ({@link #decide}); what
 * fails goes to a review list instead of the graph. CSV: the deterministic importer runs. Both end
 * the same way: reconcile, derive category edges, store the ontology, mirror (KgBuildService).
 */
@Service
public class OntologyPopulationService {

    private static final Logger log = LoggerFactory.getLogger(OntologyPopulationService.class);

    private final KnowledgeService knowledge;
    private final KgBuildService builds;

    public OntologyPopulationService(KnowledgeService knowledge, KgBuildService builds) {
        this.knowledge = knowledge;
        this.builds = builds;
    }

    /** A triple as resolved to vocabulary terms, or the reason it is not allowed. */
    record Decision(String subject, String predicate, String object, String reason) {
        boolean accepted() {
            return reason == null;
        }
    }

    static Decision decide(Triple t, Map<String, Object> vocabulary, Map<String, Object> ontology) {
        String s = OntologyRules.resolve(vocabulary, t.subject());
        String o = OntologyRules.resolve(vocabulary, t.object());
        String reason = OntologyRules.checkTriple(t.subject(), t.predicate(), t.object(), vocabulary, ontology);
        return new Decision(s == null ? t.subject() : s, t.predicate(), o == null ? t.object() : o, reason);
    }

    /** "PREDICATE (Domain -> Range)" lines for the extraction prompt. */
    static List<String> allowedRelations(Map<String, Object> ontology) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : listOf(ontology, "relations")) {
            out.add(str(r, "name") + " (" + str(r, "domain") + " -> " + str(r, "range") + ")");
        }
        return out;
    }

    /** Every spelling the vocabulary knows (terms and aliases), so extraction keeps the text's own spelling. */
    static List<String> surfaceForms(Map<String, Object> vocabulary) {
        Set<String> forms = new LinkedHashSet<>();
        for (Map<String, Object> t : listOf(vocabulary, "terms")) {
            if (!str(t, "term").isEmpty()) forms.add(str(t, "term"));
            forms.addAll(OntologyRules.strings(t.get("aliases")));
        }
        return List.copyOf(forms);
    }

    /**
     * Starts a build and streams its progress. The work itself runs on the chunk queue (see
     * {@link KgBuildService}); this stream only watches the kg_build row, so a closed browser does
     * not stop the build. Events: build_started, stage_start, terms_written, section_start,
     * extract_progress, section_done, csv_imported, reconciled, complete, already_exists, error.
     */
    public SseEmitter populate(String label, boolean replace) {
        SseEmitter emitter = new SseEmitter(900_000L);
        knowledge.executor().submit(() -> {
            try {
                String buildId = builds.start(label, replace, emitter);
                if (buildId != null) builds.stream(buildId, emitter);
            } catch (Exception e) {
                log.warn("[ontology] population of '{}' failed: {}", label, e.getMessage(), e);
                try {
                    knowledge.send(emitter, "error", Map.of("message",
                            e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                    emitter.completeWithError(e);
                } catch (Exception ignored) { /* client gone */ }
            }
        });
        return emitter;
    }
}
