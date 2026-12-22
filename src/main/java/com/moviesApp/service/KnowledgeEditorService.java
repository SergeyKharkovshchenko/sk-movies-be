package com.moviesApp.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviesApp.rag.OpenAiService;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;

/**
 * Manual edits of one knowledge base's graph (relations, IRIs, metadata) and suggestions for them.
 * As in the graph view, an entity is identified by its name. The builder's Section and Chunk nodes,
 * which can carry the same name as an entity, are never touched.
 */
@Service
public class KnowledgeEditorService {

    private final Driver driver;
    private final OpenAiService openAi;
    private final ObjectMapper objectMapper;
    private final KnowledgeService knowledge;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public KnowledgeEditorService(@Qualifier("neo4jDriver2") Driver driver, OpenAiService openAi,
                                  ObjectMapper objectMapper, KnowledgeService knowledge) {
        this.driver = driver;
        this.openAi = openAi;
        this.objectMapper = objectMapper;
        this.knowledge = knowledge;
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    public Map<String, Object> node(String label, String name) {
        try (Session session = driver.session()) {
            Map<String, Object> props = properties(session, label, name);

            Map<String, Object> metadata = new TreeMap<>();
            props.forEach((k, v) -> {
                if (!KgEditRules.RESERVED_KEYS.contains(k) && v != null) {
                    metadata.put(k, v instanceof List<?> l
                            ? String.join("; ", l.stream().map(String::valueOf).toList()) : String.valueOf(v));
                }
            });

            List<Map<String, Object>> relations = session.run(
                    "MATCH (n:KGNode {name: $name, sourceLabel: $l})-[r]-(m:KGNode {sourceLabel: $l}) " +
                    "WHERE type(r) <> 'HAS_CHUNK' AND NOT n:Section AND NOT n:Chunk " +
                    "AND NOT m:Section AND NOT m:Chunk " +
                    "RETURN DISTINCT startNode(r).name AS source, type(r) AS type, endNode(r).name AS target, " +
                    "coalesce(r.inferred, false) AS inferred ORDER BY type, source, target",
                    Map.of("l", label, "name", name))
                    .list(r -> Map.<String, Object>of(
                            "source", r.get("source").asString(),
                            "type", r.get("type").asString(),
                            "target", r.get("target").asString(),
                            "inferred", r.get("inferred").asBoolean()));

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("iri", text(props, "iri"));
            out.put("description", text(props, "description"));
            out.put("definition", text(props, "definition"));
            out.put("aliases", GraphShape.aliasList(props.get("aliases")));
            out.put("properties", metadata);
            out.put("relations", relations);
            return out;
        }
    }

    // ── Editing ───────────────────────────────────────────────────────────────

    public void addRelation(String label, String source, String type, String target) {
        String safeType = KgEditRules.relationType(type);
        try (Session session = driver.session()) {
            long matched = session.run(
                    "MATCH (a:KGNode {name: $s, sourceLabel: $l}), (b:KGNode {name: $t, sourceLabel: $l}) " +
                    "WHERE NOT a:Section AND NOT a:Chunk AND NOT b:Section AND NOT b:Chunk " +
                    "WITH a, b ORDER BY elementId(a), elementId(b) LIMIT 1 " +
                    "MERGE (a)-[r:`" + safeType + "`]->(b) ON CREATE SET r.editedByUser = true " +
                    "RETURN count(r) AS c",
                    Map.of("l", label, "s", source, "t", target)).single().get("c").asLong();
            if (matched == 0) throw new NoSuchElementException("Both entities must exist in this knowledge base");
        }
        knowledge.mirror(label);
    }

    public void deleteRelation(String label, String source, String type, String target) {
        String safeType = KgEditRules.relationType(type);
        try (Session session = driver.session()) {
            int deleted = session.run(
                    "MATCH (:KGNode {name: $s, sourceLabel: $l})-[r:`" + safeType + "`]->" +
                    "(:KGNode {name: $t, sourceLabel: $l}) DELETE r",
                    Map.of("l", label, "s", source, "t", target)).consume().counters().relationshipsDeleted();
            if (deleted == 0) throw new NoSuchElementException("That relation no longer exists");
        }
        knowledge.mirror(label);
    }

    /** Changes a relation's source, type or target in one statement, keeping its properties. */
    public void updateRelation(String label, String source, String type, String target,
                               String newSource, String newType, String newTarget) {
        String from = KgEditRules.relationType(type);
        String to = KgEditRules.relationType(newType);
        // Deleting "the old one" after merging an identical "new one" would remove the only copy.
        if (from.equals(to) && source.equals(newSource) && target.equals(newTarget)) return;
        try (Session session = driver.session()) {
            long moved = session.run(
                    "MATCH (:KGNode {name: $s, sourceLabel: $l})-[old:`" + from + "`]->" +
                    "(:KGNode {name: $t, sourceLabel: $l}) " +
                    "MATCH (a:KGNode {name: $ns, sourceLabel: $l}), (b:KGNode {name: $nt, sourceLabel: $l}) " +
                    "WHERE NOT a:Section AND NOT a:Chunk AND NOT b:Section AND NOT b:Chunk " +
                    "WITH old, a, b ORDER BY elementId(a), elementId(b) " +
                    "WITH old, head(collect([a, b])) AS ends " +
                    "WITH old, ends[0] AS a, ends[1] AS b " +
                    "MERGE (a)-[r:`" + to + "`]->(b) " +
                    "SET r += properties(old), r.editedByUser = true, r.inferred = false " +
                    "DELETE old RETURN count(r) AS c",
                    Map.of("l", label, "s", source, "t", target, "ns", newSource, "nt", newTarget))
                    .single().get("c").asLong();
            if (moved == 0) throw new NoSuchElementException("The relation or one of the entities no longer exists");
        }
        knowledge.mirror(label);
    }

    public void setIri(String label, String name, String iri) {
        String value = KgEditRules.iri(iri);
        Map<String, Object> changes = new HashMap<>();
        changes.put("iri", value.isEmpty() ? null : value);
        apply(label, name, changes);
    }

    public void setMetadata(String label, String name, String description, String definition,
                            List<String> aliases, Map<String, Object> set, List<String> remove) {
        Map<String, Object> current;
        try (Session session = driver.session()) {
            current = properties(session, label, name);
        }
        Map<String, Object> changes = KgEditRules.propertyChanges(set, remove, current);
        if (description != null) changes.put("description", description.isBlank() ? null : description.strip());
        if (definition != null) changes.put("definition", definition.isBlank() ? null : definition.strip());
        if (aliases != null) {
            List<String> clean = aliases.stream().map(String::strip).filter(a -> !a.isEmpty()).distinct().toList();
            changes.put("aliases", clean.isEmpty() ? null : clean);
        }
        apply(label, name, changes);
    }

    /** Creates an entity (optionally typed). Returns whether its name could be embedded for search. */
    public boolean createEntity(String label, String rawName, String rawType) {
        String name = KgEditRules.entityName(rawName);
        String type = KgEditRules.entityType(rawType);
        String safeLabel = label.replaceAll("[^a-zA-Z0-9]", "_");
        try (Session session = driver.session()) {
            if (exists(session, label, name)) throw new IllegalArgumentException("'" + name + "' already exists");
            session.run("CREATE (e:KGNode:`" + safeLabel + "`" + (type.isEmpty() ? "" : ":`" + type + "`") +
                    " {name: $name, sourceLabel: $l, nodeType: 'entity', editedByUser: true})",
                    Map.of("l", label, "name", name)).consume();
        }
        boolean embedded = knowledge.reembedNames(label, List.of(), List.of(name));
        knowledge.mirror(label);
        return embedded;
    }

    /** Renames an entity; its relations follow. Refuses to merge into an existing name. */
    public boolean renameEntity(String label, String oldName, String rawNewName) {
        String newName = KgEditRules.entityName(rawNewName);
        try (Session session = driver.session()) {
            if (!exists(session, label, oldName)) throw new NoSuchElementException("Entity not found");
            if (!newName.equals(oldName) && exists(session, label, newName)) {
                throw new IllegalArgumentException("'" + newName + "' already exists");
            }
            if (newName.equals(oldName)) return true;
            session.run("MATCH (n:KGNode {name: $old, sourceLabel: $l}) WHERE NOT n:Section AND NOT n:Chunk " +
                    "SET n.name = $new", Map.of("l", label, "old", oldName, "new", newName)).consume();
        }
        boolean embedded = knowledge.reembedNames(label, List.of(oldName), List.of(newName));
        knowledge.mirror(label);
        return embedded;
    }

    private static boolean exists(Session session, String label, String name) {
        return session.run("MATCH (n:KGNode {name: $name, sourceLabel: $l}) WHERE NOT n:Section AND NOT n:Chunk " +
                "RETURN count(n) AS c", Map.of("l", label, "name", name)).single().get("c").asLong() > 0;
    }

    private void apply(String label, String name, Map<String, Object> changes) {
        try (Session session = driver.session()) {
            long matched = session.run(
                    "MATCH (n:KGNode {name: $name, sourceLabel: $l}) WHERE NOT n:Section AND NOT n:Chunk " +
                    "SET n += $changes RETURN count(n) AS c",
                    Map.of("l", label, "name", name, "changes", changes)).single().get("c").asLong();
            if (matched == 0) throw new NoSuchElementException("Entity not found");
        }
        knowledge.mirror(label);
    }

    // ── Suggestions ───────────────────────────────────────────────────────────

    /** Real Wikidata entries matching the name, so no identifier is ever made up. */
    public List<Map<String, String>> suggestIris(String name) throws Exception {
        URI uri = URI.create("https://www.wikidata.org/w/api.php?action=wbsearchentities&format=json"
                + "&language=en&uselang=en&limit=5&search=" + URLEncoder.encode(name, StandardCharsets.UTF_8));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(15))
                        .header("User-Agent", "sk-movies-kg-editor/1.0")
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Wikidata lookup failed with HTTP " + response.statusCode());
        }
        List<Map<String, String>> out = new ArrayList<>();
        for (JsonNode hit : objectMapper.readTree(response.body()).path("search")) {
            out.add(Map.of(
                    "iri", "http://www.wikidata.org/entity/" + hit.path("id").asText(),
                    "label", hit.path("label").asText(),
                    "description", hit.path("description").asText("")));
        }
        return out;
    }

    private static final String RELATION_PROMPT = """
            You help curate a knowledge graph. Suggest up to 5 relations that are MISSING for the ENTITY.
            Use only entity names from ENTITY NAMES, spelled exactly; one end of every relation must be the ENTITY.
            Prefer the existing relation types. Suggest only what the facts and passages support or strongly imply.
            Never relate two entities just because they are similar or belong to the same category.
            An empty list is better than a doubtful suggestion.
            Return ONLY JSON: {"suggestions":[{"source":"","type":"","target":"","reason":"one short sentence"}]}
            """;

    private static final String METADATA_PROMPT = """
            You help curate a knowledge graph. Suggest metadata for the ENTITY, based on its relations and the passages.
            Suggest a one-sentence description, a definition, aliases, and up to 4 extra key/value properties.
            Leave a field empty rather than guess. Do not repeat what the entity already has.
            Return ONLY JSON: {"description":"","definition":"","aliases":[""],
            "properties":[{"key":"","value":"","reason":""}]}
            """;

    public Map<String, Object> suggestRelations(String label, String name) throws Exception {
        Map<String, Object> node = node(label, name);
        List<String> names;
        List<String> types;
        try (Session session = driver.session()) {
            names = session.run(
                    "MATCH (n:KGNode {sourceLabel: $l}) WHERE NOT n:Chunk AND NOT n:Section " +
                    "RETURN DISTINCT n.name AS v ORDER BY v LIMIT 300", Map.of("l", label)).list(r -> r.get("v").asString());
            types = session.run(
                    "MATCH (:KGNode {sourceLabel: $l})-[r]->(:KGNode {sourceLabel: $l}) WHERE type(r) <> 'HAS_CHUNK' " +
                    "RETURN DISTINCT type(r) AS v ORDER BY v", Map.of("l", label)).list(r -> r.get("v").asString());
        }
        JsonNode reply = ask(RELATION_PROMPT, context(label, name, node)
                + "\nEXISTING RELATION TYPES: " + String.join(", ", types)
                + "\nENTITY NAMES: " + String.join(", ", names));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> existing = (List<Map<String, Object>>) node.get("relations");
        List<Map<String, String>> out = new ArrayList<>();
        for (JsonNode s : reply.path("suggestions")) {
            String source = s.path("source").asText();
            String target = s.path("target").asText();
            String type;
            try {
                type = KgEditRules.relationType(s.path("type").asText());
            } catch (IllegalArgumentException e) {
                continue;
            }
            boolean aboutEntity = source.equals(name) || target.equals(name);
            boolean known = existing.stream().anyMatch(r -> r.get("source").equals(source)
                    && r.get("type").equals(type) && r.get("target").equals(target));
            if (aboutEntity && !known && !source.equals(target) && names.contains(source) && names.contains(target)) {
                out.add(Map.of("source", source, "type", type, "target", target, "reason", s.path("reason").asText()));
            }
        }
        return Map.of("suggestions", out);
    }

    public Map<String, Object> suggestMetadata(String label, String name) throws Exception {
        JsonNode reply = ask(METADATA_PROMPT, context(label, name, node(label, name)));
        List<String> aliases = new ArrayList<>();
        reply.path("aliases").forEach(a -> {
            String alias = a.asText().strip();
            if (!alias.isEmpty() && !aliases.contains(alias)) aliases.add(alias);
        });
        List<Map<String, String>> properties = new ArrayList<>();
        for (JsonNode p : reply.path("properties")) {
            String key = p.path("key").asText().strip();
            String value = p.path("value").asText().strip();
            if (!key.isEmpty() && !value.isEmpty() && !KgEditRules.RESERVED_KEYS.contains(key)) {
                properties.add(Map.of("key", key, "value", value, "reason", p.path("reason").asText()));
            }
        }
        return Map.of("description", reply.path("description").asText("").strip(),
                "definition", reply.path("definition").asText("").strip(),
                "aliases", aliases, "properties", properties);
    }

    private String context(String label, String name, Map<String, Object> node) throws Exception {
        List<String> passages;
        try (Session session = driver.session()) {
            passages = session.run(
                    "MATCH (c:KGNode:Chunk {sourceLabel: $l}) WHERE toLower(c.text) CONTAINS toLower($name) " +
                    "RETURN substring(c.text, 0, 800) AS v LIMIT 3",
                    Map.of("l", label, "name", name)).list(r -> r.get("v").asString());
        }
        return "ENTITY: " + name + "\nCURRENT DATA: " + objectMapper.writeValueAsString(node)
                + "\nPASSAGES:\n" + String.join("\n---\n", passages);
    }

    private JsonNode ask(String system, String user) throws Exception {
        String reply = openAi.chatDesignWithUsage(0.2, 1200, List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user))).content().strip();
        if (reply.startsWith("```")) {
            reply = reply.replaceAll("(?s)^```[a-z]*\\n?", "").replaceAll("\\n?```$", "").strip();
        }
        return objectMapper.readTree(reply);
    }

    private static Map<String, Object> properties(Session session, String label, String name) {
        Record record = session.run(
                "MATCH (n:KGNode {name: $name, sourceLabel: $l}) WHERE NOT n:Section AND NOT n:Chunk " +
                "RETURN properties(n) AS props ORDER BY elementId(n) LIMIT 1",
                Map.of("l", label, "name", name)).stream().findFirst().orElse(null);
        if (record == null) throw new NoSuchElementException("Entity not found");
        return record.get("props").asMap();
    }

    private static String text(Map<String, Object> props, String key) {
        return props.get(key) == null ? "" : String.valueOf(props.get(key));
    }
}
