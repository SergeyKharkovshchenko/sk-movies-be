package com.moviesApp.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.Value;
import org.springframework.stereotype.Service;

import com.moviesApp.service.SummarySimilarity.Comparison;
import com.moviesApp.service.SummarySimilarity.MovieMatch;
import com.moviesApp.service.SummarySimilarity.Ranked;
import com.moviesApp.service.SummarySimilarity.Row;

/**
 * Similar users from their reviews. Each review of a user gets a vector (see {@link ReviewText} and
 * {@link SummarySimilarity}), stored on the {@code Review} node as {@code summaryEmbedding}. Nothing
 * about the user, not even the name, goes into the vector, so two users with the same opinions get the
 * same vectors. Users are compared movie by movie in {@link SummarySimilarity}.
 */
@Service
public class ReviewSimilarityService {

    private static final String REVIEW_USER = "`USERS_NEO4J.CSV`";

    private final Neo4jService neo4j;
    private final ReviewTextEmbedder embedder;

    public ReviewSimilarityService(Neo4jService neo4j, ReviewTextEmbedder embedder) {
        this.neo4j = neo4j;
        this.embedder = embedder;
    }

    /**
     * Embeds every review of the user and stores the vectors on the reviews, replacing earlier ones.
     *
     * @return userId, embeddingDim and movieCount
     * @throws IllegalArgumentException when the user has no reviews
     */
    public Map<String, Object> embedUser(String userId) throws Exception {
        List<Map<String, Object>> reviews = neo4j.queryList("""
                MATCH (:User {userId: $userId})<-[:%s]-(rv:Review)-[:MOVIES]->(m:Movie)
                RETURN elementId(rv) AS id, m.movieTitle AS title, rv.rating AS rating,
                       coalesce(rv.reviewSummary, '') AS summary, coalesce(rv.reviewText, '') AS text
                """.formatted(REVIEW_USER), Map.of("userId", userId), r -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", r.get("id").asString());
            row.put("title", r.get("title").asString(""));
            row.put("rating", r.get("rating").asInt(5));
            row.put("summary", r.get("summary").asString(""));
            row.put("text", r.get("text").asString(""));
            return row;
        });
        if (reviews.isEmpty()) {
            throw new IllegalArgumentException("User " + userId + " has no reviews to embed");
        }

        // One request: the review texts first, then the bare titles whose vectors are subtracted.
        List<String> texts = new ArrayList<>();
        for (Map<String, Object> review : reviews) {
            texts.add(ReviewText.forReview((String) review.get("title"), (String) review.get("summary"),
                    (String) review.get("text"), (Integer) review.get("rating")));
        }
        int titlesFrom = texts.size();
        for (Map<String, Object> review : reviews) {
            texts.add(ReviewText.forMovie((String) review.get("title")));
        }
        List<float[]> vectors = embedder.embed(texts);
        if (vectors.size() != texts.size()) {
            throw new IllegalStateException("Expected " + texts.size() + " vectors, got " + vectors.size());
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        int dimensions = 0;
        for (int i = 0; i < reviews.size(); i++) {
            float[] vector = minus(vectors.get(i), vectors.get(titlesFrom + i));
            dimensions = vector.length;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", reviews.get(i).get("id"));
            row.put("vector", toDoubles(vector));
            row.put("text", texts.get(i));
            rows.add(row);
        }
        neo4j.querySingle("""
                UNWIND $rows AS row
                MATCH (rv:Review) WHERE elementId(rv) = row.id
                SET rv.summaryEmbedding = row.vector, rv.embeddedText = row.text
                RETURN count(rv) AS stored
                """, Map.of("rows", rows), r -> r.get("stored").asLong());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("embeddingDim", (long) dimensions);
        result.put("movieCount", (long) reviews.size());
        return result;
    }

    /** True when the user has reviews and every one of them has a vector. */
    public boolean hasEmbedding(String userId) {
        Map<String, Long> counts = neo4j.querySingle("""
                MATCH (:User {userId: $userId})<-[:%s]-(rv:Review)
                RETURN count(rv) AS total, count(rv.summaryEmbedding) AS embedded
                """.formatted(REVIEW_USER), Map.of("userId", userId),
                r -> Map.of("total", r.get("total").asLong(), "embedded", r.get("embedded").asLong()));
        return counts != null && counts.get("embedded") > 0 && counts.get("embedded").equals(counts.get("total"));
    }

    /** The users most similar to {@code userId}, best first, as {userId, similarity, rank}. */
    public List<Map<String, Object>> similar(String userId, int limit) {
        List<Ranked> ranked = SummarySimilarity.rank(userId, loadRows(), limit);
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("userId", ranked.get(i).userId());
            row.put("similarity", ranked.get(i).similarity());
            row.put("rank", (long) (i + 1));
            result.add(row);
        }
        return result;
    }

    /**
     * Why two users are similar: the similarity and, for every movie both reviewed, the two summaries,
     * ratings and the similarity of that pair of reviews. Null when either user has no vectors.
     */
    public Map<String, Object> explain(String userId, String otherUserId) {
        Map<String, List<Row>> rowsByUser = loadRows();
        List<Row> mine = rowsByUser.get(userId);
        List<Row> theirs = rowsByUser.get(otherUserId);
        if (mine == null || theirs == null) {
            return null;
        }
        Comparison comparison = SummarySimilarity.compare(mine, theirs);

        List<Map<String, Object>> shared = new ArrayList<>();
        for (MovieMatch match : comparison.perMovie()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("movieId", match.movieId());
            row.put("movieTitle", match.movieTitle());
            row.put("rating", match.rating());
            row.put("otherRating", match.otherRating());
            row.put("summary", match.summary());
            row.put("otherSummary", match.otherSummary());
            row.put("similarity", match.similarity());
            shared.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("otherUserId", otherUserId);
        result.put("similarity", comparison.similarity());
        result.put("dimensions", (long) mine.get(0).vector().length);
        result.put("sharedMovies", shared);
        return result;
    }

    /** Every stored review vector, grouped by user. */
    Map<String, List<Row>> loadRows() {
        record Loaded(String userId, Row row) {
        }
        List<Loaded> loaded = neo4j.queryList("""
                MATCH (u:User)<-[:%s]-(rv:Review)-[:MOVIES]->(m:Movie)
                WHERE rv.summaryEmbedding IS NOT NULL
                RETURN u.userId AS userId, m.movieId AS movieId, m.movieTitle AS title, rv.rating AS rating,
                       coalesce(rv.reviewSummary, '') AS summary, rv.summaryEmbedding AS vector
                """.formatted(REVIEW_USER), Map.of(), r -> {
            List<Double> doubles = r.get("vector").asList(Value::asDouble);
            float[] vector = new float[doubles.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = doubles.get(i).floatValue();
            }
            return new Loaded(r.get("userId").asString(), new Row(r.get("movieId").asString(),
                    r.get("title").asString(""), r.get("summary").asString(""), r.get("rating").asInt(0), vector));
        });
        Map<String, List<Row>> byUser = new LinkedHashMap<>();
        for (Loaded item : loaded) {
            byUser.computeIfAbsent(item.userId(), k -> new ArrayList<>()).add(item.row());
        }
        return byUser;
    }

    static float[] minus(float[] a, float[] b) {
        float[] result = new float[a.length];
        for (int i = 0; i < a.length; i++) {
            result[i] = a[i] - b[i];
        }
        return result;
    }

    private static List<Double> toDoubles(float[] vector) {
        List<Double> list = new ArrayList<>(vector.length);
        for (float value : vector) {
            list.add((double) value);
        }
        return list;
    }
}
