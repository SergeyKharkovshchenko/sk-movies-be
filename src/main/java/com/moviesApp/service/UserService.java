package com.moviesApp.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.types.Node;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.moviesApp.entities.User;

@Service
public class UserService {

        private final Neo4jService neo4j;
        private final ReviewSimilarityService similarity;

        public UserService(Neo4jService neo4j, ReviewSimilarityService similarity) {
                this.neo4j = neo4j;
                this.similarity = similarity;
        }

        public List<User> getAllUsers() {
                String query = "MATCH (u:User)<-[r:`USERS_NEO4J.CSV`]-(:Review) " +
                                "WITH u, count(r) AS numReviews " +
                                "ORDER BY numReviews DESC " +
                                "RETURN u, numReviews " +
                                "LIMIT 20";

                List<User> users = new ArrayList<>(neo4j.queryList(query, Map.of(), UserService::toUser));

                // The test user (see TestUserService) has fewer reviews than the top 20, but is always listed.
                if (users.stream().noneMatch(u -> TestUserRules.TEST_USER_ID.equals(u.getUserId()))) {
                        User testUser = neo4j.querySingle(
                                        "MATCH (u:User {userId: $userId, testUser: true})<-[r:`USERS_NEO4J.CSV`]-(:Review) " +
                                                        "WITH u, count(r) AS numReviews RETURN u, numReviews",
                                        Map.of("userId", TestUserRules.TEST_USER_ID), UserService::toUser);
                        if (testUser != null) {
                                users.add(testUser);
                                users.sort(Comparator.comparingInt((User u) -> -u.getNumberOfReviews().intValue()));
                        }
                }
                return users;
        }

        private static User toUser(org.neo4j.driver.Record r) {
                Node userNode = r.get("u").asNode();
                User user = new User();
                user.setId(userNode.get("id").asString());
                user.setUserId(userNode.get("userId").asString());
                user.setNumberOfReviews(r.get("numReviews").asNumber());
                return user;
        }

        /**
         * Embeds all reviews of the user (see {@link ReviewSimilarityService}). The answer keeps the shape
         * the page expects: a one-element list with userId, embeddingDim and movieCount, or with an error.
         */
        @CacheEvict(value = "similarityExplain", allEntries = true)
        public List<Map<String, Object>> createUserEmbedding(String userId) {
                try {
                        return List.of(similarity.embedUser(userId));
                } catch (Exception e) {
                        return List.of(Map.of("error", "Failed: " + e.getMessage(), "userId", userId));
                }
        }

        /** True when every review of the user has a vector (needed for similarity search). */
        public boolean hasEmbedding(String userId) {
                return similarity.hasEmbedding(userId);
        }

        /**
         * Explains why two users are similar: the similarity, and for each movie both reviewed the two
         * summaries and ratings with the similarity of that pair, plus the direct rating comparison. Returns
         * null when either user has no embedding. The key prefix is the shape version: bump it when the
         * result gets new fields, so entries cached in Postgres by an older build are not served.
         */
        @Cacheable(value = "similarityExplain", key = "'v3|' + #userId + '|' + #otherUserId", unless = "#result == null")
        public Map<String, Object> explainSimilarity(String userId, String otherUserId) {
                Map<String, Object> explanation = similarity.explain(userId, otherUserId);
                if (explanation == null) {
                        return null;
                }
                Map<String, Object> result = new LinkedHashMap<>(explanation);
                Map<String, Map<String, Integer>> ratings = ratingsByUser(List.of(userId, otherUserId));
                result.putAll(RatingMatch.compare(ratings.getOrDefault(userId, Map.of()),
                                ratings.getOrDefault(otherUserId, Map.of())));
                return result;
        }

        /** Every rating of the given users: userId to (movieId to rating). */
        private Map<String, Map<String, Integer>> ratingsByUser(List<String> userIds) {
                Map<String, Map<String, Integer>> byUser = new java.util.HashMap<>();
                neo4j.queryList("""
                                MATCH (m:Movie)<-[REVIEWED_FROM_CSV]-(rv:Review)-[:`USERS_NEO4J.CSV`]->(u:User)
                                WHERE u.userId IN $userIds AND rv.rating IS NOT NULL
                                RETURN u.userId AS userId, m.movieId AS movieId, rv.rating AS rating
                                """, Map.of("userIds", userIds),
                                r -> byUser.computeIfAbsent(r.get("userId").asString(), k -> new java.util.HashMap<>())
                                                .put(r.get("movieId").asString(), r.get("rating").asInt()));
                return byUser;
        }

        /** The users most similar to the target by their reviews, each with the direct rating comparison. */
        public List<Map<String, Object>> getSimilarUsers(String targetUserId, int limit) {
                return withRatingMatch(targetUserId, similarity.similar(targetUserId, limit));
        }

        /** Adds the direct rating comparison (sharedMovieCount, avgRatingGap, ratingMatch) to each row. */
        private List<Map<String, Object>> withRatingMatch(String targetUserId, List<Map<String, Object>> similar) {
                if (similar.isEmpty()) {
                        return similar;
                }
                List<String> ids = new ArrayList<>();
                ids.add(targetUserId);
                similar.forEach(row -> ids.add((String) row.get("userId")));
                Map<String, Map<String, Integer>> ratings = ratingsByUser(ids);
                Map<String, Integer> mine = ratings.getOrDefault(targetUserId, Map.of());

                List<Map<String, Object>> result = new ArrayList<>();
                for (Map<String, Object> row : similar) {
                        Map<String, Object> merged = new java.util.LinkedHashMap<>(row);
                        merged.putAll(RatingMatch.compare(mine,
                                        ratings.getOrDefault((String) row.get("userId"), Map.of())));
                        result.add(merged);
                }
                return result;
        }
}
