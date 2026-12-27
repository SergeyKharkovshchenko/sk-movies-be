package com.moviesApp.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.Value;
import org.neo4j.driver.types.Node;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.moviesApp.entities.User;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URI;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class UserService {

        private final Neo4jService neo4j;

        // Not imported: Value would clash with org.neo4j.driver.Value above.
        @org.springframework.beans.factory.annotation.Value("${JINA_API_KEY}")
        private String jinaApiKey;

        public UserService(Neo4jService neo4j) {
                this.neo4j = neo4j;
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

        // public List<Map<String, Object>> createRatingsEmbedding() {
        // String query = "MATCH
        // (m:Movie)<-[REVIEWED_FROM_CSV]-(rv:Review)-[r:`USERS_NEO4J.CSV`]->(u:User ) "
        // +
        // "WHERE u.userId IN ['ur4445210'] " +
        // "WITH u, m, rv.rating as test " +
        // "ORDER BY m.movieTitle " +
        // "WITH u, collect(DISTINCT {movieId: m.movieId, title: m.movieTitle, rating:
        // test})[0..9] as topMovies "
        // +

        // "UNWIND topMovies as movieData " +

        // // ✅ 1. embedText с toString(rating)
        // "WITH u, movieData, " +
        // " ('User: ' + u.userId + ' | Movie: ' + movieData.title + ' | Rating: ' +
        // toString(movieData.rating)) AS embedText "
        // +

        // // ✅ 2. Ollama
        // "CALL
        // apoc.load.json('http://localhost:11434/api/embeddings?model=nomic-embed-text&prompt='
        // + " +
        // " apoc.text.urlencode(embedText)) " +
        // "YIELD value as ollamaResponse " +

        // // ✅ 3. WITH embedding (ЕДИНСТВЕННЫЙ раз!)
        // "WITH u, movieData, ollamaResponse.embedding AS embedding " +

        // // ✅ 4. Сохраняем
        // "MERGE (u)-[:HAS_MOVIE_EMBED]->(eme:UserMovieEmbedding { " +
        // " userId: u.userId, " +
        // " movieId: movieData.movieId " +
        // "}) " +
        // "SET eme.embedding = embedding, " + // ✅ embedding, НЕ ollamaResponse!
        // " eme.rating = movieData.rating, " +
        // " eme.movieTitle = movieData.title " +

        // "RETURN u.userId, eme.movieId, eme.movieTitle, eme.rating";

        // return neo4j.queryList(
        // query,
        // Map.of("userIds", List.of("ur4445210")),
        // r -> Map.of(
        // "userId", r.get("u.userId").asString(),
        // "movieId", r.get("eme.movieId").asString(),
        // "movieTitle", r.get("eme.movieTitle").asString(),
        // "rating", r.get("eme.rating").asDouble()));
        // }

        // public List<Map<String, Object>> ollamaTest() throws Exception {
        // String apiKey =
        // (key now comes from JINA_API_KEY)
        // REPLACE with real key
        // // from jina.ai dashboard!

        // Map<String, Object> payload = Map.of(
        // "model", "jina-embeddings-v5-text-small",
        // "task", "retrieval.query",
        // "dimensions", 1024,
        // // "input", List.of("test"));
        // "input", "test");

        // String jsonBody = new ObjectMapper().writeValueAsString(payload);

        // HttpClient client = HttpClient.newHttpClient();
        // HttpRequest request = HttpRequest.newBuilder()
        // .uri(URI.create("https://api.jina.ai/v1/embeddings"))
        // .header("Authorization", "Bearer " + apiKey)
        // .header("Content-Type", "application/json")
        // .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
        // .build();

        // HttpResponse<String> response = client.send(request,
        // HttpResponse.BodyHandlers.ofString());

        // if (response.statusCode() != 200) {
        // throw new RuntimeException("Jina API failed " + response.statusCode() + ": "
        // + response.body());
        // }

        // // Debug: Print raw response
        // System.out.println("Jina response: " + response.body());

        // // Map<String, Object> result = new ObjectMapper().readValue(response.body(),
        // // Map.class);

        // // // Safe parsing with null checks
        // // @SuppressWarnings("unchecked")
        // // List<Map<String, Object>> data = (List<Map<String, Object>>)
        // // result.get("data");
        // // if (data == null || data.isEmpty()) {
        // // throw new RuntimeException("No data in response: " + response.body());
        // // }

        // // Map<String, Object> firstItem = data.get(0);
        // // @SuppressWarnings("unchecked")
        // // List<Double> embedding = (List<Double>) firstItem.get("embedding");
        // // if (embedding == null || embedding.isEmpty()) {
        // // throw new RuntimeException("Empty embedding: " + firstItem);
        // // }

        // // String cypher = """
        // // CREATE (e:TestEmbedding {first3dims: $first3dims, dim: $dim})
        // // RETURN e
        // // """;

        // // Map<String, Object> params = Map.of(
        // // "first3dims", embedding.subList(0, Math.min(3, embedding.size())),
        // // "dim", embedding.size());

        // // return neo4j.queryList(cypher, params,
        // // r -> Map.of(
        // // "first3dims", r.get("e.first3dims").asList(v -> v.asDouble()),
        // // "dim", r.get("e.dim").asLong()));
        // }

        // private Object toParamValue(Object value) {
        // if (value instanceof Value v) {
        // if (v.isNull())
        // return null;
        // String typeName = v.type().name();
        // System.out.println("Converting value of type: " + typeName + " with value: "
        // + v);
        // return switch (typeName) {
        // case "STRING" -> v.asString();
        // case "NUMBER" -> v.asDouble();
        // case "LIST" -> v.asList(this::toParamValue);
        // default -> v.asObject();
        // };
        // }
        // return value;
        // }

        @CacheEvict(value = "similarityExplain", allEntries = true)
        public List<Map<String, Object>> createRatingsEmbeddingSafe() throws Exception {

                try {

                        // Get top 10 movies for user first
                        String getMoviesQuery = """
                                        MATCH (m:Movie)<-[REVIEWED_FROM_CSV]-(rv:Review)-[r:`USERS_NEO4J.CSV`]->(u:User)
                                        WHERE u.userId IN ['ur4445210']
                                        RETURN u.userId AS userId,
                                               collect(DISTINCT {movieId: m.movieId, title: m.movieTitle, rating: rv.rating})[0..9] AS topMovies
                                        """;

                        List<Map<String, Object>> movieData = neo4j.queryList(getMoviesQuery,
                                        Map.of("userIds", List.of("ur4445210")),
                                        r -> Map.of(
                                                        "userId", r.get("userId").asString(),
                                                        "topMovies", r.get("topMovies").asList()));

                        String apiKey = jinaApiKey;

                        HttpClient client = HttpClient.newHttpClient();

                        List<Map<String, Object>> results = new ArrayList<>();

                        for (Map<String, Object> userMovies : movieData) {
                                String userId = (String) userMovies.get("userId");
                                @SuppressWarnings("unchecked")
                                List<Map<String, Object>> topMovies = (List<Map<String, Object>>) userMovies
                                                .get("topMovies");

                                System.out.println("Processing user: " + userId + " with movies: " + topMovies);

                                for (Map<String, Object> movie : topMovies) {
                                        String embedText = String.format("User: %s | Movie: %s | Rating: %s",
                                                        userId, movie.get("title"), movie.get("rating"));

                                        // Jina API call
                                        Map<String, Object> payload = Map.of(
                                                        "model", "jina-embeddings-v5-text-small",
                                                        "task", "retrieval.query",
                                                        "dimensions", 1024,
                                                        "input", List.of(embedText));

                                        String jsonBody = new ObjectMapper().writeValueAsString(payload);

                                        System.out.println("jsonBody: " + jsonBody);

                                        HttpRequest request = HttpRequest.newBuilder()
                                                        .uri(URI.create("https://api.jina.ai/v1/embeddings"))
                                                        .header("Authorization", "Bearer " + apiKey)
                                                        .header("Content-Type", "application/json")
                                                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                                                        .build();

                                        HttpResponse<String> response = client.send(request,
                                                        HttpResponse.BodyHandlers.ofString());

                                        if (response.statusCode() != 200) {
                                                throw new RuntimeException("Jina failed for " + embedText + ": " +
                                                                response.body());
                                        }

                                        Map<String, Object> result = new ObjectMapper().readValue(response.body(),
                                                        Map.class);
                                        com.moviesApp.rag.JinaUsage.record("user-profile", "jina-embeddings-v5-text-small", 1, result);
                                        @SuppressWarnings("unchecked")
                                        List<Map<String, Object>> data = (List<Map<String, Object>>) result.get("data");
                                        @SuppressWarnings("unchecked")
                                        List<Double> embedding = (List<Double>) data.get(0).get("embedding");

                                        // Save to Neo4j
                                        String cypher = """
                                                        MERGE (u:User {userId: 'ur4445210' })
                                                        MERGE (u)-[:HAS_MOVIE_EMBED]->(eme:UserMovieEmbedding {
                                                        userId: 'ur4445210',
                                                        movieId: $movieId,
                                                        movieTitle: $movieTitle
                                                        })
                                                        SET eme.embedding = $embedding,
                                                        eme.rating = $rating,
                                                        eme.movieTitle = $movieTitle
                                                        RETURN u.userId, eme.movieId, eme.movieTitle, eme.rating
                                                        """;

                                        // System.out.println("movie: " + movie);

                                        Map<String, Object> params = Map.ofEntries(
                                                        Map.entry("userId", userId != null ? userId : "unknown"),
                                                        Map.entry("movieId", movie.getOrDefault("movieId", "unknown")),
                                                        Map.entry("movieTitle", movie.getOrDefault("title", "N/A")),
                                                        Map.entry("rating", movie.getOrDefault("rating", 0)),
                                                        Map.entry("embedding", embedding));

                                        // System.out.println("cypher: " + cypher);
                                        // System.out.println("params: " + params);
                                        // System.out.println("neoResult: " + neoResult);

                                        List<Map<String, Object>> neoResult = neo4j.queryList(cypher, params,
                                                        r -> Map.of(
                                                                        "userId", r.get("u.userId").asString(),
                                                                        "movieId", r.get("eme.movieId").asString(),
                                                                        "movieTitle",
                                                                        r.get("eme.movieTitle").asString(),
                                                                        "rating", r.get("eme.rating").asDouble()));

                                        System.out.println("neoResult: " + neoResult);

                                        results.addAll(neoResult);
                                }
                        }

                        return results;

                } catch (Exception e) {
                        // log.error("Embedding creation failed: {}", e.getMessage(), e);
                        return List.of(Map.of(
                                        "error", "Failed: " + e.getMessage(),
                                        "userId", "ur4445210"));
                }
        }

        @CacheEvict(value = "similarityExplain", allEntries = true)
        public List<Map<String, Object>> createRatingsEmbeddingSafe2() throws Exception {
                try {
                        // Get top 10 movies for user first
                        String getMoviesQuery = """
                                        MATCH (m:Movie)<-[REVIEWED_FROM_CSV]-(rv:Review)-[r:`USERS_NEO4J.CSV`]->(u:User)
                                        WHERE u.userId IN $userIds
                                        RETURN u.userId AS userId,
                                               collect(DISTINCT {movieId: m.movieId, movieTitle: m.movieTitle, rating: rv.rating})[0..9] AS topMovies
                                        """;

                        List<Map<String, Object>> movieData = neo4j.queryList(getMoviesQuery,
                                        Map.of("userIds", List.of("ur4445210")),
                                        r -> Map.of(
                                                        "userId", r.get("userId").asString(),
                                                        "topMovies", r.get("topMovies").asList()));

                        String apiKey = jinaApiKey;
                        HttpClient client = HttpClient.newHttpClient();

                        List<Map<String, Object>> results = new ArrayList<>();

                        for (Map<String, Object> userMovies : movieData) {
                                String userId = (String) userMovies.get("userId");
                                @SuppressWarnings("unchecked")
                                List<Map<String, Object>> topMovies = (List<Map<String, Object>>) userMovies
                                                .get("topMovies");

                                System.out.println(
                                                "Processing user: " + userId + " with " + topMovies.size() + " movies");

                                // Collect ALL embeddings for this user
                                List<List<Double>> allMovieEmbeddings = new ArrayList<>();

                                for (Map<String, Object> movie : topMovies) {
                                        String embedText = String.format("User: %s | Movie: %s | Rating: %s",
                                                        userId, movie.get("movieTitle"), movie.get("rating"));

                                        // Jina API call
                                        Map<String, Object> payload = Map.of(
                                                        "model", "jina-embeddings-v5-text-small",
                                                        "task", "retrieval.query",
                                                        "dimensions", 1024,
                                                        "input", List.of(embedText));

                                        String jsonBody = new ObjectMapper().writeValueAsString(payload);
                                        HttpRequest request = HttpRequest.newBuilder()
                                                        .uri(URI.create("https://api.jina.ai/v1/embeddings"))
                                                        .header("Authorization", "Bearer " + apiKey)
                                                        .header("Content-Type", "application/json")
                                                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                                                        .build();

                                        HttpResponse<String> response = client.send(request,
                                                        HttpResponse.BodyHandlers.ofString());

                                        if (response.statusCode() != 200) {
                                                throw new RuntimeException("Jina failed for " + embedText + ": "
                                                                + response.body());
                                        }

                                        Map<String, Object> result = new ObjectMapper().readValue(response.body(),
                                                        Map.class);
                                        com.moviesApp.rag.JinaUsage.record("user-profile", "jina-embeddings-v5-text-small", 1, result);
                                        @SuppressWarnings("unchecked")
                                        List<Map<String, Object>> data = (List<Map<String, Object>>) result.get("data");
                                        @SuppressWarnings("unchecked")
                                        List<Double> embedding = (List<Double>) data.get(0).get("embedding");

                                        allMovieEmbeddings.add(embedding);
                                        System.out.println("Got embedding for " + movie.get("movieTitle") + " dim="
                                                        + embedding.size());
                                }

                                // Compute average embedding (1024 dimensions)
                                List<Double> avgEmbedding = computeAverageEmbedding(allMovieEmbeddings);

                                // Create/update SINGLE user profile embedding
                                String profileCypher = """
                                                MERGE (u:User {userId: $userId})
                                                MERGE (u)-[:HAS_PROFILE_EMBED]->(upe:UserProfileEmbedding {userId: $userId})
                                                SET upe.profileEmbedding = $avgEmbedding,
                                                    upe.movieCount = size($movieEmbeddings)
                                                RETURN u.userId AS userId,
                                                       size(upe.profileEmbedding) AS embeddingDim,
                                                       upe.movieCount AS movieCount
                                                """;

                                Map<String, Object> profileParams = Map.of(
                                                "userId", userId,
                                                "avgEmbedding", avgEmbedding,
                                                "movieEmbeddings", allMovieEmbeddings // For movieCount
                                );

                                List<Map<String, Object>> profileResult = neo4j.queryList(profileCypher, profileParams,
                                                r -> Map.of(
                                                                "userId", r.get("userId").asString(),
                                                                "embeddingDim", r.get("embeddingDim").asLong(),
                                                                "movieCount", r.get("movieCount").asLong()));

                                System.out.println("Created profile for " + userId + ": " + profileResult);
                                results.addAll(profileResult);
                        }

                        return results;

                } catch (Exception e) {
                        return List.of(Map.of(
                                        "error", "Failed: " + e.getMessage(),
                                        "userId", "ur4445210"));
                }
        }

        private List<Map<String, Object>> fetchUserTopMovies(String userId) {
                String getMoviesQuery = """
                                MATCH (m:Movie)<-[REVIEWED_FROM_CSV]-(rv:Review)-[r:`USERS_NEO4J.CSV`]->(u:User)
                                WHERE u.userId = $userId
                                RETURN u.userId AS userId,
                                       collect(DISTINCT {movieId: m.movieId, movieTitle: m.movieTitle, rating: rv.rating})[0..9] AS topMovies
                                """;
                return neo4j.queryList(getMoviesQuery,
                                Map.of("userId", userId),
                                r -> Map.of(
                                                "userId", r.get("userId").asString(),
                                                "topMovies", r.get("topMovies").asList()));
        }

        private List<List<Double>> generateMovieEmbeddings(String userId, List<Map<String, Object>> topMovies)
                        throws Exception {
                System.out.println(
                                "Processing user: " + userId + " with " + topMovies.size() + " movies");

                String apiKey = jinaApiKey;
                HttpClient client = HttpClient.newHttpClient();

                List<List<Double>> allMovieEmbeddings = new ArrayList<>();

                for (Map<String, Object> movie : topMovies) {
                        String embedText = String.format("User: %s | Movie: %s | Rating: %s",
                                        userId, movie.get("movieTitle"), movie.get("rating"));

                        Map<String, Object> payload = Map.of(
                                        "model", "jina-embeddings-v5-text-small",
                                        "task", "retrieval.query",
                                        "dimensions", 1024,
                                        "input", List.of(embedText));

                        String jsonBody = new ObjectMapper().writeValueAsString(payload);
                        HttpRequest request = HttpRequest.newBuilder()
                                        .uri(URI.create("https://api.jina.ai/v1/embeddings"))
                                        .header("Authorization", "Bearer " + apiKey)
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                                        .build();

                        HttpResponse<String> response = client.send(request,
                                        HttpResponse.BodyHandlers.ofString());

                        if (response.statusCode() != 200) {
                                throw new RuntimeException("Jina failed for " + embedText + ": "
                                                + response.body());
                        }

                        Map<String, Object> result = new ObjectMapper().readValue(response.body(),
                                        Map.class);
                        com.moviesApp.rag.JinaUsage.record("user-profile", "jina-embeddings-v5-text-small", 1, result);
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> data = (List<Map<String, Object>>) result.get("data");
                        @SuppressWarnings("unchecked")
                        List<Double> embedding = (List<Double>) data.get(0).get("embedding");

                        allMovieEmbeddings.add(embedding);
                        System.out.println("Got embedding for " + movie.get("movieTitle") + " dim="
                                        + embedding.size());
                }

                return allMovieEmbeddings;
        }

        @CacheEvict(value = "similarityExplain", allEntries = true)
        public List<Map<String, Object>> createRatingsEmbeddingSafe3(String userId) throws Exception {

                try {
                        List<Map<String, Object>> movieData = fetchUserTopMovies(userId);
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> topMovies = (List<Map<String, Object>>) movieData.get(0)
                                        .get("topMovies");
                        List<List<Double>> allMovieEmbeddings = generateMovieEmbeddings(userId, topMovies);

                        List<Double> avgEmbedding = computeAverageEmbedding(allMovieEmbeddings);

                        String profileCypher = """
                                        MERGE (u:User {userId: $userId})
                                        MERGE (u)-[:HAS_PROFILE_EMBED]->(upe:UserProfileEmbedding {userId: $userId})
                                        SET upe.profileEmbedding = $avgEmbedding,
                                            upe.movieCount = size($movieEmbeddings)
                                        RETURN u.userId AS userId,
                                               size(upe.profileEmbedding) AS embeddingDim,
                                               upe.movieCount AS movieCount
                                        """;

                        Map<String, Object> profileParams = Map.of(
                                        "userId", userId,
                                        "avgEmbedding", avgEmbedding,
                                        "movieEmbeddings", allMovieEmbeddings);

                        List<Map<String, Object>> profileResult = neo4j.queryList(profileCypher, profileParams,
                                        r -> Map.of(
                                                        "userId", r.get("userId").asString(),
                                                        "embeddingDim", r.get("embeddingDim").asLong(),
                                                        "movieCount", r.get("movieCount").asLong()));

                        System.out.println("Created profile for " + userId + ": " + profileResult);
                        return profileResult;

                } catch (Exception e) {
                        return List.of(Map.of(
                                        "error", "Failed: " + e.getMessage(),
                                        "userId", userId));
                }
        }

        private List<Double> computeAverageEmbedding(List<List<Double>> embeddings) {
                if (embeddings.isEmpty())
                        return List.of();

                int dim = embeddings.get(0).size(); // 1024
                List<Double> avg = new ArrayList<>(Collections.nCopies(dim, 0.0));

                for (List<Double> emb : embeddings) {
                        for (int i = 0; i < dim; i++) {
                                avg.set(i, avg.get(i) + emb.get(i));
                        }
                }

                // Divide by count
                for (int i = 0; i < dim; i++) {
                        avg.set(i, avg.get(i) / embeddings.size());
                }
                return avg;
        }

        /** True when the user already has a stored profile embedding (needed for similarity search). */
        public boolean hasProfileEmbedding(String userId) {
                return neo4j.exists("""
                                MATCH (:User {userId: $userId})-[:HAS_PROFILE_EMBED]->(up:UserProfileEmbedding)
                                WHERE up.profileEmbedding IS NOT NULL
                                RETURN 1 LIMIT 1
                                """, Map.of("userId", userId));
        }

        /**
         * Explains why two users are similar: the cosine similarity of their stored profile embeddings and the
         * movies each profile was built from (the same selection the embedding step uses), with what they
         * share. Returns null when either user has no embedding.
         */
        // The key prefix is the shape version: bump it when the result gets new fields, so entries cached
        // in Postgres by an older build are not served.
        @Cacheable(value = "similarityExplain", key = "'v2|' + #userId + '|' + #otherUserId", unless = "#result == null")
        public Map<String, Object> explainSimilarity(String userId, String otherUserId) {
                Map<String, Object> pair = neo4j.querySingle("""
                                MATCH (a:User {userId: $a})-[:HAS_PROFILE_EMBED]->(ap:UserProfileEmbedding),
                                      (b:User {userId: $b})-[:HAS_PROFILE_EMBED]->(bp:UserProfileEmbedding)
                                WHERE ap.profileEmbedding IS NOT NULL AND bp.profileEmbedding IS NOT NULL
                                RETURN gds.similarity.cosine(ap.profileEmbedding, bp.profileEmbedding) AS similarity,
                                       size(ap.profileEmbedding) AS dimensions
                                """, Map.of("a", userId, "b", otherUserId),
                                r -> Map.of("similarity", r.get("similarity").asDouble(),
                                                "dimensions", r.get("dimensions").asLong()));
                if (pair == null) {
                        return null;
                }

                List<Map<String, Object>> mine = profileMovies(userId);
                List<Map<String, Object>> theirs = profileMovies(otherUserId);

                Map<String, Object> result = new java.util.LinkedHashMap<>();
                result.put("userId", userId);
                result.put("otherUserId", otherUserId);
                result.put("similarity", pair.get("similarity"));
                result.put("dimensions", pair.get("dimensions"));
                result.put("movies", mine);
                result.put("otherMovies", theirs);
                result.put("sharedMovies", SimilarityExplainer.sharedMovies(mine, theirs));
                result.put("sharedGenres", SimilarityExplainer.sharedGenres(mine, theirs));
                Map<String, Map<String, Integer>> ratings = ratingsByUser(List.of(userId, otherUserId));
                result.putAll(RatingMatch.compare(ratings.getOrDefault(userId, Map.of()),
                                ratings.getOrDefault(otherUserId, Map.of())));
                return result;
        }

        /** The movies a user's profile embedding is built from, each with its genres. */
        private List<Map<String, Object>> profileMovies(String userId) {
                List<Map<String, Object>> data = fetchUserTopMovies(userId);
                if (data.isEmpty()) {
                        return List.of();
                }
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> movies = (List<Map<String, Object>>) data.get(0).get("topMovies");
                List<String> ids = movies.stream().map(m -> String.valueOf(m.get("movieId"))).toList();

                Map<String, List<String>> genresById = new java.util.HashMap<>();
                neo4j.queryList("""
                                MATCH (m:Movie)-[:MOVIES]->(:MovieGenre)-[:GENRES]->(g:Genre)
                                WHERE m.movieId IN $ids
                                RETURN m.movieId AS movieId, collect(DISTINCT g.genreName) AS genres
                                """, Map.of("ids", ids),
                                r -> genresById.put(r.get("movieId").asString(),
                                                r.get("genres").asList(Value::asString)));

                List<Map<String, Object>> result = new ArrayList<>();
                for (Map<String, Object> movie : movies) {
                        Map<String, Object> row = new java.util.LinkedHashMap<>();
                        row.put("movieId", movie.get("movieId"));
                        row.put("movieTitle", movie.get("movieTitle"));
                        row.put("rating", movie.get("rating"));
                        row.put("genres", genresById.getOrDefault(String.valueOf(movie.get("movieId")), List.of()));
                        result.add(row);
                }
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

        public List<Map<String, Object>> getSimilarUsers(String targetUserId, int limit) {
                // String cypher = """
                // MATCH (u:User {userId:
                // $targetUserId})-[:HAS_PROFILE_EMBED]->(up:UserProfileEmbedding)
                // WITH up.profileEmbedding AS givenEmbedding
                // MATCH (otherUser:User)-[:HAS_PROFILE_EMBED]->(otherUp:UserProfileEmbedding)
                // WHERE otherUp.profileEmbedding IS NOT NULL
                // AND otherUser.userId <> $targetUserId
                // WITH otherUser, otherUp.profileEmbedding AS otherEmbedding, givenEmbedding
                // WITH otherUser, gds.similarity.cosine(givenEmbedding, otherEmbedding) AS
                // similarity
                // ORDER BY similarity DESC
                // RETURN otherUser.userId AS userId,
                // similarity,
                // rank() OVER (ORDER BY similarity DESC) + 1 AS rank
                // LIMIT $limit
                // """;

                String cypher = """
                                MATCH (u:User {userId: $targetUserId})-[:HAS_PROFILE_EMBED]->(up:UserProfileEmbedding)
                                WITH up.profileEmbedding AS givenEmbedding
                                MATCH (otherUser:User)-[:HAS_PROFILE_EMBED]->(otherUp:UserProfileEmbedding)
                                WHERE otherUp.profileEmbedding IS NOT NULL
                                  AND otherUser.userId <> $targetUserId
                                WITH otherUser.userId AS userId,
                                     gds.similarity.cosine(givenEmbedding, otherUp.profileEmbedding) AS similarity
                                ORDER BY similarity DESC
                                WITH collect(userId)[0..$limit] AS topUserIds,
                                     collect(similarity)[0..$limit] AS topSimilarities
                                UNWIND range(0, size(topUserIds)-1) AS idx
                                RETURN topUserIds[idx] AS userId,
                                       topSimilarities[idx] AS similarity,
                                       idx + 1 AS rank
                                ORDER BY rank ASC
                                """;

                Map<String, Object> params = Map.of(
                                "targetUserId", targetUserId,
                                "limit", limit);

                List<Map<String, Object>> similar = neo4j.queryList(cypher, params,
                                r -> Map.of(
                                                "userId", r.get("userId").asString(),
                                                "similarity", r.get("similarity").asDouble(),
                                                "rank", r.get("rank").asLong()));
                return withRatingMatch(targetUserId, similar);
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