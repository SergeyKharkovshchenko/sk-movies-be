package com.moviesApp.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;

/**
 * A made-up user for trying the similarity features: it picks the ten most reviewed movies, stores the
 * test user's own ratings and reviews in Neo4j in the same shape as the imported users, and removes them
 * again. Everything it creates carries {@code testUser: true}, and deleting only touches such nodes.
 */
@Service
public class TestUserService {

    private static final String REVIEW_USER_REL = "`USERS_NEO4J.CSV`";
    private static final DateTimeFormatter REVIEW_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);

    private final Neo4jService neo4j;
    private final ReviewSimilarityService similarity;

    public TestUserService(Neo4jService neo4j, ReviewSimilarityService similarity) {
        this.neo4j = neo4j;
        this.similarity = similarity;
    }

    /** The ten movies with the most reviews (the test user's own reviews do not count). */
    public List<Map<String, Object>> topMovies() {
        return neo4j.queryList("""
                MATCH (m:Movie)<-[:MOVIES]-(r:Review)
                WHERE coalesce(r.testUser, false) = false
                WITH m, count(r) AS reviews, avg(r.rating) AS averageRating
                ORDER BY reviews DESC, m.movieTitle
                LIMIT 10
                RETURN m.movieId AS movieId, m.movieTitle AS movieTitle, reviews, averageRating
                """, Map.of(), r -> Map.of(
                "movieId", r.get("movieId").asString(),
                "movieTitle", r.get("movieTitle").asString(),
                "reviews", r.get("reviews").asLong(),
                "averageRating", r.get("averageRating").isNull() ? 0.0 : r.get("averageRating").asDouble()));
    }

    /** Whether the test user is in Neo4j, with the reviews stored for them. */
    public Map<String, Object> status() {
        List<Map<String, Object>> reviews = neo4j.queryList("""
                MATCH (u:User {userId: $userId, testUser: true})<-[:%s]-(r:Review)-[:MOVIES]->(m:Movie)
                RETURN m.movieId AS movieId, m.movieTitle AS movieTitle, r.rating AS rating,
                       r.reviewSummary AS summary, r.reviewText AS text
                ORDER BY m.movieTitle
                """.formatted(REVIEW_USER_REL), Map.of("userId", TestUserRules.TEST_USER_ID), r -> Map.of(
                "movieId", r.get("movieId").asString(),
                "movieTitle", r.get("movieTitle").asString(),
                "rating", r.get("rating").asInt(),
                "summary", r.get("summary").isNull() ? "" : r.get("summary").asString(),
                "text", r.get("text").isNull() ? "" : r.get("text").asString()));
        boolean exists = !reviews.isEmpty() || neo4j.exists(
                "MATCH (u:User {userId: $userId, testUser: true}) RETURN 1 LIMIT 1",
                Map.of("userId", TestUserRules.TEST_USER_ID));
        return Map.of("userId", TestUserRules.TEST_USER_ID, "exists", exists, "reviews", reviews);
    }

    /**
     * Stores the test user and their reviews, replacing any earlier version, and embeds the reviews so the
     * user can be compared with the others at once. A failed embedding (Jina down, no credit) does not undo
     * the user: the answer says {@code embedded: false} with the reason, and the page can retry.
     *
     * @throws IllegalArgumentException for invalid input, an unknown movie, or when a real user already
     *                                  has the id {@code test_user}
     */
    @CacheEvict(value = "similarityExplain", allEntries = true)
    public Map<String, Object> create(List<Map<String, Object>> submitted) {
        List<Map<String, Object>> reviews = TestUserRules.clean(submitted);
        List<String> movieIds = reviews.stream().map(r -> (String) r.get("movieId")).toList();

        if (neo4j.exists("MATCH (u:User {userId: $userId}) WHERE coalesce(u.testUser, false) = false RETURN 1 LIMIT 1",
                Map.of("userId", TestUserRules.TEST_USER_ID))) {
            throw new IllegalArgumentException(
                    "A user with the id " + TestUserRules.TEST_USER_ID + " already exists and is not a test user");
        }
        Long known = neo4j.querySingle("MATCH (m:Movie) WHERE m.movieId IN $ids RETURN count(m) AS n",
                Map.of("ids", movieIds), r -> r.get("n").asLong());
        if (known == null || known != movieIds.size()) {
            throw new IllegalArgumentException("One of the movies does not exist");
        }

        delete();
        Long created = neo4j.querySingle("""
                MERGE (u:User {userId: $userId})
                SET u.testUser = true
                WITH u
                UNWIND $reviews AS rv
                MATCH (m:Movie {movieId: rv.movieId})
                CREATE (r:Review {reviewId: rv.reviewId, rating: rv.rating, reviewDate: $date,
                                  reviewSummary: rv.summary, reviewText: rv.text,
                                  isSpoiler: false, testUser: true})
                CREATE (r)-[:MOVIES]->(m)
                CREATE (r)-[:%s]->(u)
                RETURN count(r) AS created
                """.formatted(REVIEW_USER_REL), Map.of(
                "userId", TestUserRules.TEST_USER_ID,
                "reviews", reviews,
                "date", LocalDate.now().format(REVIEW_DATE)), r -> r.get("created").asLong());
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("userId", TestUserRules.TEST_USER_ID);
        result.put("reviews", created == null ? 0L : created);
        try {
            similarity.embedUser(TestUserRules.TEST_USER_ID);
            result.put("embedded", true);
        } catch (Exception e) {
            result.put("embedded", false);
            result.put("embeddingError", String.valueOf(e.getMessage()));
        }
        return result;
    }

    /** Removes the test user and their reviews (the vectors live on the reviews). Real users are never touched. */
    @CacheEvict(value = "similarityExplain", allEntries = true)
    public Map<String, Object> delete() {
        Long deleted = neo4j.querySingle("""
                MATCH (u:User {userId: $userId, testUser: true})
                OPTIONAL MATCH (u)<-[:%s]-(r:Review {testUser: true})
                WITH u, collect(DISTINCT r) AS reviews
                FOREACH (x IN reviews | DETACH DELETE x)
                DETACH DELETE u
                RETURN size(reviews) AS deleted
                """.formatted(REVIEW_USER_REL), Map.of("userId", TestUserRules.TEST_USER_ID),
                r -> r.get("deleted").asLong());
        return Map.of("userId", TestUserRules.TEST_USER_ID, "deleted", deleted == null ? 0L : deleted);
    }

    /**
     * The users who reviewed most of the given movies, with their rating and review summary of each, so the
     * test user's ratings can be chosen to resemble one of them. Test users are left out.
     */
    public List<Map<String, Object>> topUsers(List<String> movieIds, int limit) {
        int effectiveLimit = Math.max(1, Math.min(limit, 50));
        return neo4j.queryList("""
                MATCH (u:User)<-[:%s]-(r:Review)-[:MOVIES]->(m:Movie)
                WHERE m.movieId IN $movieIds AND coalesce(r.testUser, false) = false
                WITH u, collect({movieId: m.movieId, rating: r.rating, summary: coalesce(r.reviewSummary, '')}) AS ratings
                ORDER BY size(ratings) DESC, u.userId
                LIMIT $limit
                RETURN u.userId AS userId, ratings
                """.formatted(REVIEW_USER_REL), Map.of("movieIds", movieIds, "limit", effectiveLimit),
                r -> Map.of("userId", r.get("userId").asString(), "ratings", r.get("ratings").asList()));
    }
}
