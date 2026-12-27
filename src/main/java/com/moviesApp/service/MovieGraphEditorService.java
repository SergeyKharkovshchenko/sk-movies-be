package com.moviesApp.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

/**
 * Lets the knowledge-graph editor (relations and metadata tabs) work on the live movie graph, the same way it
 * works on an imported knowledge base. Movies, genres and users are the entities; the relations are
 * {@code User REVIEWED Movie} and {@code Movie HAS_GENRE Genre}; a movie's plot is its description, and its
 * duration and every user's rating, summary and review are properties ({@code rating ur123},
 * {@code summary ur123}, {@code review ur123}; on a user: {@code rating <movie title>} and so on).
 */
@Service
public class MovieGraphEditorService {

    public static final String REVIEWED = "REVIEWED";
    public static final String HAS_GENRE = "HAS_GENRE";
    private static final String REVIEW_USER = "`USERS_NEO4J.CSV`";
    private static final List<String> REVIEW_FIELDS = List.of("rating", "summary", "review");

    private final Neo4jService neo4j;
    private final MovieGraphKnowledgeService graph;

    public MovieGraphEditorService(Neo4jService neo4j, MovieGraphKnowledgeService graph) {
        this.neo4j = neo4j;
        this.graph = graph;
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    /** The shape the editor shows: name, description (a movie's plot), properties and relations. */
    public Map<String, Object> node(String name) {
        String movieId = movieId(name);
        boolean user = movieId == null && exists("MATCH (u:User {userId: $n}) RETURN u", name);
        boolean genre = movieId == null && !user && exists("MATCH (g:Genre {genreName: $n}) RETURN g", name);
        if (movieId == null && !user && !genre) throw new NoSuchElementException("Node not found: " + name);

        Map<String, Object> properties = new TreeMap<>();
        String description = "";
        if (movieId != null) {
            Map<String, Object> movie = neo4j.querySingle(
                    "MATCH (m:Movie {movieId: $id}) RETURN m.duration AS duration, m.plotSummary AS plot",
                    Map.of("id", movieId), r -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("duration", r.get("duration").asString(""));
                        row.put("plot", r.get("plot").asString(""));
                        return row;
                    });
            properties.put("movieId", movieId);
            properties.put("duration", movie.get("duration"));
            description = String.valueOf(movie.get("plot"));
        }
        if (movieId != null || user) {
            for (Map<String, Object> rv : graph.reviews(name)) {
                String other = String.valueOf(movieId != null ? rv.get("userId") : rv.get("movieTitle"));
                properties.put("rating " + other, String.valueOf(rv.get("rating")));
                properties.put("summary " + other, String.valueOf(rv.get("reviewSummary")));
                properties.put("review " + other, String.valueOf(rv.get("reviewText")));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("iri", "");
        out.put("description", description);
        out.put("definition", "");
        out.put("aliases", List.of());
        out.put("properties", properties);
        out.put("relations", relations(name, movieId != null, user));
        return out;
    }

    private List<Map<String, Object>> relations(String name, boolean movie, boolean user) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (movie || user) {
            String match = movie
                    ? "MATCH (u:User)<-[:%s]-(:Review)-[:MOVIES]->(m:Movie {movieTitle: $n})"
                    : "MATCH (u:User {userId: $n})<-[:%s]-(:Review)-[:MOVIES]->(m:Movie)";
            out.addAll(neo4j.queryList(match.formatted(REVIEW_USER)
                    + " RETURN DISTINCT u.userId AS source, m.movieTitle AS target ORDER BY source, target",
                    Map.of("n", name), r -> relation(r.get("source").asString(""), REVIEWED, r.get("target").asString(""))));
        }
        if (movie || !user) {
            String match = movie
                    ? "MATCH (m:Movie {movieTitle: $n})-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre)"
                    : "MATCH (m:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre {genreName: $n})";
            out.addAll(neo4j.queryList(match
                    + " RETURN DISTINCT m.movieTitle AS source, g.genreName AS target ORDER BY source, target",
                    Map.of("n", name), r -> relation(r.get("source").asString(""), HAS_GENRE, r.get("target").asString(""))));
        }
        return out;
    }

    // ── Editing relations ─────────────────────────────────────────────────────

    public void addRelation(String source, String type, String target) {
        if (!HAS_GENRE.equals(type)) {
            throw new IllegalArgumentException(REVIEWED.equals(type)
                    ? "A review is created by writing it (the test_user page), not by adding a relation"
                    : "Only " + HAS_GENRE + " relations can be added to the movie graph");
        }
        String movieId = movieId(source);
        if (movieId == null) throw new IllegalArgumentException("A genre goes from a movie: " + source + " is not a movie");
        if (!exists("MATCH (g:Genre {genreName: $n}) RETURN g", target)) {
            throw new IllegalArgumentException(target + " is not a genre");
        }
        if (neo4j.exists("MATCH (:Movie {movieId: $id})-[:MOVIES]->(:MovieGenre)-[:GENRES]->(:Genre {genreName: $g}) RETURN 1",
                Map.of("id", movieId, "g", target))) {
            return;
        }
        // One MovieGenre node per movie (the id is unique) holds all of its genres.
        neo4j.querySingle("""
                MATCH (m:Movie {movieId: $id}), (g:Genre {genreName: $g})
                MERGE (mg:MovieGenre {`:START_ID(Movie)`: $id})
                MERGE (m)-[:MOVIES]->(mg)
                MERGE (mg)-[:GENRES]->(g)
                RETURN id(mg) AS id""", Map.of("id", movieId, "g", target), r -> r.get("id").asLong());
    }

    public void deleteRelation(String source, String type, String target) {
        if (HAS_GENRE.equals(type)) {
            // Only the link to this genre goes; the movie's MovieGenre node goes with its last genre.
            neo4j.querySingle("""
                    MATCH (:Movie {movieTitle: $s})-[:MOVIES]->(mg:MovieGenre)-[r:GENRES]->(:Genre {genreName: $t})
                    DELETE r
                    WITH DISTINCT mg
                    OPTIONAL MATCH (mg)-[left:GENRES]->()
                    WITH mg, count(left) AS remaining
                    FOREACH (_ IN CASE WHEN remaining = 0 THEN [1] ELSE [] END | DETACH DELETE mg)
                    RETURN remaining AS c""", Map.of("s", source, "t", target), r -> r.get("c").asLong());
        } else if (REVIEWED.equals(type)) {
            // The review and the junction nodes of the import that hang on it.
            neo4j.querySingle("""
                    MATCH (:User {userId: $s})<-[:%s]-(rv:Review)-[:MOVIES]->(:Movie {movieTitle: $t})
                    OPTIONAL MATCH (j)--(rv) WHERE j:ReviewMovie OR j:UserReview
                    DETACH DELETE j, rv RETURN count(*) AS c""".formatted(REVIEW_USER),
                    Map.of("s", source, "t", target), r -> r.get("c").asLong());
        } else {
            throw new IllegalArgumentException("Unknown relation type " + type);
        }
    }

    public void updateRelation(Relation before, Relation after) {
        if (!HAS_GENRE.equals(before.type()) || !HAS_GENRE.equals(after.type())) {
            throw new IllegalArgumentException("Only " + HAS_GENRE + " relations can be changed; delete and write the review again instead");
        }
        // Add first, so a bad new genre leaves the old one in place.
        addRelation(after.source(), after.type(), after.target());
        if (!(before.source().equals(after.source()) && before.target().equals(after.target()))) {
            deleteRelation(before.source(), before.type(), before.target());
        }
    }

    // ── Editing the entity ────────────────────────────────────────────────────

    /** Genres can be created; movies come from the data and users from the reviews they wrote. */
    public void createEntity(String name, String type) {
        if (type != null && !type.isBlank() && !"Genre".equalsIgnoreCase(type)) {
            throw new IllegalArgumentException("Only genres can be created here; movies and users come from the data");
        }
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) throw new IllegalArgumentException("The name cannot be empty");
        if (exists("MATCH (g:Genre {genreName: $n}) RETURN g", clean)) throw new IllegalArgumentException("Genre " + clean + " already exists");
        neo4j.querySingle("CREATE (g:Genre {genreName: $n}) RETURN g.genreName AS n", Map.of("n", clean), r -> r.get("n").asString());
    }

    public void renameEntity(String name, String newName) {
        String movieId = movieId(name);
        if (movieId != null) {
            graph.editMovie(movieId, newName, null, null);
        } else if (exists("MATCH (g:Genre {genreName: $n}) RETURN g", name)) {
            graph.renameGenre(name, newName);
        } else {
            throw new IllegalArgumentException("Users cannot be renamed: their id is part of their reviews");
        }
    }

    /**
     * The metadata tab. A movie's description is its plot and its {@code duration} can change; ratings,
     * summaries and reviews change the review (the user's vectors are rebuilt). Nothing can be removed.
     */
    public Map<String, Object> setMetadata(String name, String description, Map<String, Object> set, List<String> remove) {
        if (remove != null && !remove.isEmpty()) {
            throw new IllegalArgumentException("Properties of the movie graph cannot be removed; edit their value instead");
        }
        String movieId = movieId(name);
        boolean user = movieId == null && exists("MATCH (u:User {userId: $n}) RETURN u", name);
        if (movieId == null && !user) {
            if (description != null && !description.isBlank() || set != null && !set.isEmpty()) {
                throw new IllegalArgumentException("A genre has no properties to edit");
            }
            return Map.of();
        }

        String duration = null;
        Map<String, Map<String, Object>> reviews = new LinkedHashMap<>(); // other end -> field -> value
        for (Map.Entry<String, Object> e : (set == null ? Map.<String, Object>of() : set).entrySet()) {
            String key = e.getKey();
            String value = String.valueOf(e.getValue());
            if (movieId != null && key.equals("duration")) {
                duration = value;
                continue;
            }
            String field = REVIEW_FIELDS.stream().filter(f -> key.startsWith(f + " ")).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("'" + key + "' can't be edited as metadata"));
            reviews.computeIfAbsent(key.substring(field.length() + 1), k -> new LinkedHashMap<>()).put(field, value);
        }

        if (movieId != null && (description != null || duration != null)) {
            Map<String, Object> current = node(name);
            boolean plotChanged = description != null && !description.equals(current.get("description"));
            graph.editMovie(movieId, null, duration, plotChanged ? description : null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> r : reviews.entrySet()) {
            String userId = movieId != null ? r.getKey() : name;
            String reviewMovieId = movieId != null ? movieId : movieId(r.getKey());
            if (reviewMovieId == null) throw new IllegalArgumentException("No movie named " + r.getKey());
            Map<String, Object> f = r.getValue();
            Integer rating;
            try {
                rating = f.containsKey("rating") ? Integer.valueOf(String.valueOf(f.get("rating")).strip()) : null;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("A rating is a whole number from 1 to 10");
            }
            out.putAll(graph.editReview(userId, reviewMovieId, rating,
                    (String) f.get("summary"), (String) f.get("review")));
        }
        return out;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    public record Relation(String source, String type, String target) {}

    private String movieId(String title) {
        return neo4j.querySingle("MATCH (m:Movie {movieTitle: $t}) RETURN m.movieId AS id", Map.of("t", title),
                r -> r.get("id").asString(null));
    }

    private boolean exists(String cypher, String name) {
        return neo4j.exists(cypher, Map.of("n", name));
    }

    private static Map<String, Object> relation(String source, String type, String target) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("source", source);
        r.put("type", type);
        r.put("target", target);
        r.put("inferred", false);
        return r;
    }
}
