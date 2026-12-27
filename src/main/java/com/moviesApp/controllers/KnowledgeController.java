package com.moviesApp.controllers;

import com.moviesApp.entities.Relation;
import com.moviesApp.service.KnowledgeService;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping
public class KnowledgeController {

    private static final Set<String> KNOWLEDGE_CACHES = Set.of("suggestGraph", "suggestSections");

    private final KnowledgeService knowledgeService;
    private final CacheManager     cacheManager;

    public KnowledgeController(KnowledgeService knowledgeService, CacheManager cacheManager) {
        this.knowledgeService = knowledgeService;
        this.cacheManager     = cacheManager;
    }

    /**
     * Step 1 (structured): GPT suggests entities, sections assigned to entities,
     * and entity-to-entity relationships. FE shows for review, then calls /knowledge/process-graph.
     * Body: { "text": "..." }
     */
    @PostMapping("/knowledge/suggest-graph")
    public ResponseEntity<?> suggestGraph(@RequestBody Map<String, String> body) {
        String text = body.get("text");
        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "text is required"));
        }
        try {
            String key = text.trim();
            var cache = cacheManager.getCache("suggestGraph");
            boolean wasCached = cache != null && cache.get(KnowledgeService.suggestGraphCacheKey(key)) != null;
            Map<String, Object> result = new LinkedHashMap<>(knowledgeService.suggestGraph(key));
            result.put("cached", wasCached);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    /**
     * Step 2 (structured): process confirmed graph structure via SSE.
     * SSE events: entity_stored, section_start, chunk_done, extract_progress,
     *             graph_stored, embed_progress, section_done, relationships_stored,
     *             entities_embedded, complete, error
     */
    @PostMapping(value = "/knowledge/process-graph", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter processGraph(@RequestBody Map<String, Object> body) {
        String label = String.valueOf(body.getOrDefault("label", "default")).trim();
        boolean deepAnalysis = Boolean.TRUE.equals(body.get("deepAnalysis"));

        @SuppressWarnings("unchecked")
        List<Map<String, String>> entities = body.containsKey("entities")
                ? (List<Map<String, String>>) body.get("entities") : List.of();
        @SuppressWarnings("unchecked")
        List<Map<String, String>> sections = body.containsKey("sections")
                ? (List<Map<String, String>>) body.get("sections") : List.of();
        @SuppressWarnings("unchecked")
        List<Map<String, String>> entityRelationships = body.containsKey("entityRelationships")
                ? (List<Map<String, String>>) body.get("entityRelationships") : List.of();

        return knowledgeService.processGraph(label, entities, sections, entityRelationships, deepAnalysis);
    }

    /**
     * Step 1 (flat): suggest sections from raw text (no processing, no storage).
     * FE shows these to the user for review/edit, then calls /knowledge/process.
     * Body: { "text": "..." }
     * Returns: [{ "title": "Early Life", "text": "..." }, ...]
     */
    @PostMapping("/knowledge/suggest-sections")
    public ResponseEntity<?> suggestSections(@RequestBody Map<String, String> body) {
        String text = body.get("text");
        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "text is required"));
        }
        try {
            String key = text.trim();
            var cache = cacheManager.getCache("suggestSections");
            boolean wasCached = cache != null && cache.get(KnowledgeService.suggestSectionsCacheKey(key)) != null;
            List<?> sections = knowledgeService.suggestSections(key);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("sections", sections);
            result.put("cached", wasCached);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    /**
     * Step 2: process confirmed sections (after FE user review).
     * Accepts either:
     *   { "label": "napoleon", "text": "raw text..." }
     *   { "label": "napoleon", "sections": [{"title": "Career", "text": "..."}] }
     *
     * SSE events: section_start, chunk_done, extract_progress, graph_stored,
     *             embed_progress, section_done, complete, error, section_skip
     */
    @PostMapping(value = "/knowledge/process", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter process(@RequestBody Map<String, Object> body) {
        String label = String.valueOf(body.getOrDefault("label", "default")).trim();

        List<Map<String, String>> sections;
        if (body.containsKey("sections")) {
            @SuppressWarnings("unchecked")
            List<Map<String, String>> s = (List<Map<String, String>>) body.get("sections");
            sections = s;
        } else {
            String text = (String) body.get("text");
            if (text == null || text.isBlank()) {
                SseEmitter emitter = new SseEmitter();
                try {
                    emitter.send(SseEmitter.event().name("error")
                            .data("{\"message\":\"Either 'text' or 'sections' is required\"}"));
                    emitter.complete();
                } catch (Exception ignored) {}
                return emitter;
            }
            sections = List.of(Map.of("title", label, "text", text.trim()));
        }

        return knowledgeService.process(sections, label);
    }

    /**
     * Deterministic CSV import: no LLM step. Each file's rows become graph nodes/relationships
     * by column-naming convention (see KnowledgeService#importCsv), plus a flattened-sentence
     * embedding per entity row. Idempotent (MERGE-based) -- can be re-run or combined with a
     * text-derived KB under the same label.
     * Body: { "label": "insurance-claims", "files": [{ "name": "Claim.csv", "content": "..." }] }
     * (A "deepAnalysis" field is ignored: CSV imports never add model knowledge.)
     */
    @PostMapping("/knowledge/import-csv")
    public ResponseEntity<Map<String, Object>> importCsv(@RequestBody Map<String, Object> body) {
        String label = String.valueOf(body.getOrDefault("label", "default")).trim();
        @SuppressWarnings("unchecked")
        List<Map<String, String>> files = body.containsKey("files")
                ? (List<Map<String, String>>) body.get("files") : List.of();
        if (files.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "files is required"));
        }
        try {
            return ResponseEntity.ok(knowledgeService.importCsv(label, files));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @PostMapping("/napoleon-chat")
    public ResponseEntity<Map<String, Object>> napoleonChat(@RequestBody Map<String, Object> body) {
        try {
            String question = (String) body.get("question");
            String label    = String.valueOf(body.getOrDefault("label", "default"));
            if (question == null || question.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "question is required"));
            }

            @SuppressWarnings("unchecked")
            List<Map<String, String>> history = body.containsKey("history")
                    ? (List<Map<String, String>>) body.get("history")
                    : List.of();

            List<Map<String, String>> messages = new java.util.ArrayList<>(history);
            messages.add(Map.of("role", "user", "content", question));

            double  temperature   = body.containsKey("temperature")   ? ((Number) body.get("temperature")).doubleValue()  : 0.7;
            int     maxTokens     = body.containsKey("maxTokens")     ? ((Number) body.get("maxTokens")).intValue()         : 800;
            int     topK          = body.containsKey("topK")          ? ((Number) body.get("topK")).intValue()              : 0;
            int     neighborLimit = body.containsKey("neighborLimit") ? ((Number) body.get("neighborLimit")).intValue()     : 0;
            int     maxHops       = body.containsKey("maxHops")       ? ((Number) body.get("maxHops")).intValue()           : 0;
            String  ragMode       = String.valueOf(body.getOrDefault("ragMode", "combined"));
            boolean strict        = Boolean.TRUE.equals(body.get("strict"));
            String  seedPriority  = String.valueOf(body.getOrDefault("seedPriority", "graph"));
            boolean text2cypher   = Boolean.TRUE.equals(body.get("text2cypher"));

            return ResponseEntity.ok(
                    knowledgeService.chat(question, label, messages, temperature, maxTokens, topK, neighborLimit, maxHops, ragMode, strict, seedPriority, text2cypher));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    /**
     * LLM-as-judge for the FE's "compare" rag mode -- judges two already-generated answers to
     * the same question. Body: { question, answerA, labelA, answerB, labelB }.
     */
    @PostMapping("/knowledge/compare-analyze")
    public ResponseEntity<Map<String, Object>> compareAnalyze(@RequestBody Map<String, String> body) {
        try {
            String question = body.get("question");
            String answerA  = body.get("answerA");
            String answerB  = body.get("answerB");
            if (question == null || question.isBlank() || answerA == null || answerB == null) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "question, answerA, and answerB are required"));
            }
            String labelA = body.getOrDefault("labelA", "A");
            String labelB = body.getOrDefault("labelB", "B");
            return ResponseEntity.ok(knowledgeService.compareAnalyze(question, answerA, labelA, answerB, labelB));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @DeleteMapping("/knowledge/{label}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable String label) {
        try {
            return ResponseEntity.ok(knowledgeService.delete(label));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @GetMapping("/knowledge/status")
    public ResponseEntity<Map<String, Object>> status() {
        try {
            return ResponseEntity.ok(knowledgeService.status());
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @GetMapping("/knowledge/labels")
    public ResponseEntity<List<String>> labels() {
        try {
            List<String> labels = new ArrayList<>(knowledgeService.labels());
            // The live movie graph (no copy), served by MovieGraphKnowledgeController.
            if (!labels.contains("movies")) labels.add("movies");
            return ResponseEntity.ok(labels);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    /** Full node/edge graph for one knowledge base -- { nodes: [{id, labels}], edges: [{source, target, type}] }. */
    @GetMapping("/knowledge/graph/{label}")
    public ResponseEntity<Map<String, Object>> graph(@PathVariable String label) {
        try {
            return ResponseEntity.ok(knowledgeService.graph(label));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    /** Detail panel data for one node: properties, aliases, definition, in/out edges, taxonomy. */
    @GetMapping("/knowledge/graph/{label}/node")
    public ResponseEntity<Map<String, Object>> node(@PathVariable String label, @RequestParam String name) {
        try {
            Map<String, Object> details = knowledgeService.nodeDetails(label, name);
            return details == null
                    ? ResponseEntity.status(404).body(Map.of("error", "node not found"))
                    : ResponseEntity.ok(details);
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    /**
     * Parent-child pairs only (from the opt-in "deep analysis" taxonomy step at process time),
     * for the FE's collapsible hierarchy tree -- same { parent, child } shape as /relations.
     */
    @GetMapping("/knowledge/graph/{label}/hierarchy")
    public ResponseEntity<List<Relation>> hierarchy(@PathVariable String label) {
        try {
            return ResponseEntity.ok(knowledgeService.hierarchy(label));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    /** Clear all knowledge caches (suggestGraph + suggestSections). */
    @DeleteMapping("/knowledge/cache")
    public ResponseEntity<Map<String, Object>> clearAllCaches() {
        List<String> cleared = new ArrayList<>();
        for (String name : KNOWLEDGE_CACHES) {
            var cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
                cleared.add(name);
            }
        }
        return ResponseEntity.ok(Map.of("cleared", cleared));
    }

    /** Clear one specific knowledge cache by name. */
    @DeleteMapping("/knowledge/cache/{name}")
    public ResponseEntity<Map<String, Object>> clearCache(@PathVariable String name) {
        if (!KNOWLEDGE_CACHES.contains(name)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Unknown cache '" + name + "'",
                    "available", KNOWLEDGE_CACHES
            ));
        }
        var cache = cacheManager.getCache(name);
        if (cache != null) cache.clear();
        return ResponseEntity.ok(Map.of("cleared", name));
    }
}
