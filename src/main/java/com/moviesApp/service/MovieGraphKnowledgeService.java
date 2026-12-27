package com.moviesApp.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;

/**
 * The movie graph as a knowledge base named {@value #LABEL}, read live from the movies database and edited
 * in place. Nothing is copied: movies, genres and users are the nodes, "reviewed" and "has genre" the edges,
 * and the reviews are shown on the movie and user nodes.
 */
@Service
public class MovieGraphKnowledgeService {

    public static final String LABEL = "movies";
    private static final String REVIEW_USER = "`USERS_NEO4J.CSV`";
    private static final int MAX_TEXT = 4000;

    private final Neo4jService neo4j;
    private final ReviewSimilarityService similarity;

    public MovieGraphKnowledgeService(Neo4jService neo4j, ReviewSimilarityService similarity) {
        this.neo4j = neo4j;
        this.similarity = similarity;
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    public Map<String, Object> graph() {
        List<Map<String, Object>> nodes = new ArrayList<>();
        neo4j.queryList("MATCH (m:Movie) RETURN m.movieTitle AS name ORDER BY name", Map.of(), r -> r.get("name").asString(""))
                .forEach(n -> nodes.add(node(n, "Movie", "Movie")));
        neo4j.queryList("MATCH (g:Genre) RETURN g.genreName AS name ORDER BY name", Map.of(), r -> r.get("name").asString(""))
                .forEach(n -> nodes.add(node(n, "Genre", "Genre")));
        neo4j.queryList("MATCH (u:User) RETURN u.userId AS name ORDER BY name", Map.of(), r -> r.get("name").asString(""))
                .forEach(n -> nodes.add(node(n, "User", "User")));

        List<Map<String, Object>> edges = new ArrayList<>();
        edges.addAll(neo4j.queryList("""
                MATCH (u:User)<-[:%s]-(:Review)-[:MOVIES]->(m:Movie)
                RETURN DISTINCT u.userId AS source, m.movieTitle AS target
                """.formatted(REVIEW_USER), Map.of(), r -> edge(r.get("source").asString(""), r.get("target").asString(""), "REVIEWED")));
        edges.addAll(neo4j.queryList("""
                MATCH (m:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre)
                RETURN DISTINCT m.movieTitle AS source, g.genreName AS target
                """, Map.of(), r -> edge(r.get("source").asString(""), r.get("target").asString(""), "HAS_GENRE")));
        GraphShape.addDegrees(nodes, edges);
        return Map.of("nodes", nodes, "edges", edges);
    }

    /** Detail panel for a movie, genre or user node; null when none has that name. */
    public Map<String, Object> node(String name) {
        Map<String, Object> p = Map.of("name", name);
        Map<String, Object> movie = neo4j.querySingle(
                "MATCH (m:Movie {movieTitle: $name}) RETURN properties(m) AS props", p, r -> r.get("props").asMap());
        if (movie != null) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("kind", "Movie");
            for (String k : List.of("movieId", "duration", "plotSummary")) if (movie.get(k) != null) props.put(k, movie.get(k));
            for (Map<String, Object> rv : reviewsOf("m.movieTitle = $name", p)) {
                props.put("review " + rv.get("userId"), reviewLine(rv));
            }
            List<Map<String, Object>> out = neo4j.queryList("""
                    MATCH (:Movie {movieTitle: $name})-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre)
                    RETURN DISTINCT g.genreName AS other""", p, r -> GraphShape.edgeEntry("HAS_GENRE", r.get("other").asString(""), false, null));
            List<Map<String, Object>> in = neo4j.queryList("""
                    MATCH (u:User)<-[:%s]-(:Review)-[:MOVIES]->(:Movie {movieTitle: $name})
                    RETURN DISTINCT u.userId AS other ORDER BY other""".formatted(REVIEW_USER), p,
                    r -> GraphShape.edgeEntry("REVIEWED", r.get("other").asString(""), false, null));
            return GraphShape.details(name, List.of("Movie"), withType(props, "Movie"), out, in, List.of(), List.of());
        }
        boolean genre = neo4j.exists("MATCH (g:Genre {genreName: $name}) RETURN g", p);
        if (genre) {
            List<Map<String, Object>> in = neo4j.queryList("""
                    MATCH (m:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(:Genre {genreName: $name})
                    RETURN DISTINCT m.movieTitle AS other ORDER BY other""", p,
                    r -> GraphShape.edgeEntry("HAS_GENRE", r.get("other").asString(""), false, null));
            return GraphShape.details(name, List.of("Genre"), withType(Map.of(), "Genre"), List.of(), in, List.of(), List.of());
        }
        if (neo4j.exists("MATCH (u:User {userId: $name}) RETURN u", p)) {
            Map<String, Object> props = new LinkedHashMap<>();
            for (Map<String, Object> rv : reviewsOf("u.userId = $name", p)) {
                props.put("review " + rv.get("title"), reviewLine(rv));
            }
            List<Map<String, Object>> out = neo4j.queryList("""
                    MATCH (:User {userId: $name})<-[:%s]-(:Review)-[:MOVIES]->(m:Movie)
                    RETURN DISTINCT m.movieTitle AS other ORDER BY other""".formatted(REVIEW_USER), p,
                    r -> GraphShape.edgeEntry("REVIEWED", r.get("other").asString(""), false, null));
            return GraphShape.details(name, List.of("User"), withType(props, "User"), out, List.of(), List.of(), List.of());
        }
        return null;
    }

    /** Full reviews (with text) of a movie, given by title, or of a user, given by id; empty when none. */
    public List<Map<String, Object>> reviews(String name) {
        return neo4j.queryList("""
                MATCH (u:User)<-[:%s]-(rv:Review)-[:MOVIES]->(m:Movie) WHERE u.userId = $name OR m.movieTitle = $name
                RETURN u.userId AS userId, m.movieTitle AS title, m.movieId AS movieId, rv.rating AS rating,
                       coalesce(rv.reviewSummary, '') AS summary, coalesce(rv.reviewText, '') AS text
                ORDER BY userId, title
                """.formatted(REVIEW_USER), Map.of("name", name), r -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("userId", r.get("userId").asString(""));
            row.put("movieTitle", r.get("title").asString(""));
            row.put("movieId", r.get("movieId").asString(""));
            row.put("rating", r.get("rating").asInt(0));
            row.put("reviewSummary", r.get("summary").asString(""));
            row.put("reviewText", r.get("text").asString(""));
            return row;
        });
    }

    // ── Editing ───────────────────────────────────────────────────────────────

    /** Changes the movie's title, duration or plot; null fields stay as they are. */
    public void editMovie(String movieId, String title, String duration, String plot) {
        if (title != null && title.isBlank()) throw new IllegalArgumentException("The title cannot be empty");
        if (movieId == null || movieId.isBlank()) throw new IllegalArgumentException("movieId is required");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", movieId);
        p.put("title", title == null ? null : title.strip());
        p.put("duration", duration == null ? null : limit(duration));
        p.put("plot", plot == null ? null : limit(plot));
        Object done = neo4j.querySingle("""
                MATCH (m:Movie {movieId: $id})
                SET m.movieTitle = coalesce($title, m.movieTitle),
                    m.duration = coalesce($duration, m.duration),
                    m.plotSummary = coalesce($plot, m.plotSummary)
                RETURN m.movieId AS id""", p, r -> r.get("id").asString());
        if (done == null) throw new NoSuchElementException("Movie " + movieId + " not found");
    }

    public void renameGenre(String name, String newName) {
        if (newName == null || newName.isBlank()) throw new IllegalArgumentException("The name cannot be empty");
        Object done = neo4j.querySingle("MATCH (g:Genre {genreName: $name}) SET g.genreName = $new RETURN g.genreName AS n",
                Map.of("name", name, "new", newName.strip()), r -> r.get("n").asString());
        if (done == null) throw new NoSuchElementException("Genre " + name + " not found");
    }

    /**
     * Changes one review. The user's vectors are rebuilt afterwards, because the review text is what they
     * are made from.
     *
     * @return {@code embedded}: whether the rebuild worked (the edit is kept either way)
     */
    public Map<String, Object> editReview(String userId, String movieId, Integer rating, String summary, String text) {
        if (rating != null && (rating < 1 || rating > 10)) throw new IllegalArgumentException("Rating must be 1 to 10");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("userId", userId);
        p.put("movieId", movieId);
        p.put("rating", rating);
        p.put("summary", summary == null ? null : limit(summary));
        p.put("text", text == null ? null : limit(text));
        Object done = neo4j.querySingle("""
                MATCH (:User {userId: $userId})<-[:%s]-(rv:Review)-[:MOVIES]->(:Movie {movieId: $movieId})
                SET rv.rating = coalesce($rating, rv.rating),
                    rv.reviewSummary = coalesce($summary, rv.reviewSummary),
                    rv.reviewText = coalesce($text, rv.reviewText)
                REMOVE rv.summaryEmbedding, rv.embeddedText
                RETURN rv.reviewId AS id""".formatted(REVIEW_USER), p, r -> r.get("id").asString(""));
        if (done == null) throw new NoSuchElementException("No review by " + userId + " for " + movieId);

        Map<String, Object> out = new LinkedHashMap<>();
        try {
            similarity.embedUser(userId);
            out.put("embedded", true);
        } catch (Exception e) {
            out.put("embedded", false);
            out.put("embeddingError", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return out;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private List<Map<String, Object>> reviewsOf(String where, Map<String, Object> params) {
        return neo4j.queryList("""
                MATCH (u:User)<-[:%s]-(rv:Review)-[:MOVIES]->(m:Movie) WHERE %s
                RETURN u.userId AS userId, m.movieTitle AS title, m.movieId AS movieId, rv.rating AS rating,
                       coalesce(rv.reviewSummary, '') AS summary ORDER BY userId, title
                """.formatted(REVIEW_USER, where), params, r -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("userId", r.get("userId").asString(""));
            row.put("title", r.get("title").asString(""));
            row.put("movieId", r.get("movieId").asString(""));
            row.put("rating", r.get("rating").asInt(0));
            row.put("summary", r.get("summary").asString(""));
            return row;
        });
    }

    private static String reviewLine(Map<String, Object> rv) {
        return rv.get("rating") + "/10 - " + rv.get("summary");
    }

    private static Map<String, Object> withType(Map<String, Object> props, String type) {
        Map<String, Object> p = new LinkedHashMap<>(props);
        p.put("nodeType", type);
        return p;
    }

    private static Map<String, Object> node(String id, String label, String type) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("id", id);
        n.put("nodeType", type);
        n.put("description", "");
        n.put("labels", List.of(label));
        return n;
    }

    private static Map<String, Object> edge(String source, String target, String type) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("source", source);
        e.put("target", target);
        e.put("type", type);
        e.put("inferred", false);
        return e;
    }

    private static String limit(String s) {
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
    }
}
