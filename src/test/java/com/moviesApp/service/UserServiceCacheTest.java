package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import com.cache.CaffeineConfig;
import com.cache.DefaultCacheTypeResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviesApp.entities.CachedResponse;
import com.moviesApp.repositories.CachedResponseRepository;

/**
 * The similarity explanation is cached per user pair in the database (cached_response table, faked here
 * with a map) and cleared when an embedding changes.
 */
class UserServiceCacheTest {

    @Configuration
    @Import({ CaffeineConfig.class, DefaultCacheTypeResolver.class })
    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        CachedResponseRepository cachedResponseRepository() {
            return fakeRepository(TABLE);
        }

        @Bean
        Neo4jService neo4jService() {
            return mock(Neo4jService.class);
        }

        @Bean
        ReviewSimilarityService reviewSimilarityService() {
            return mock(ReviewSimilarityService.class);
        }

        @Bean
        UserService userService(Neo4jService neo4j, ReviewSimilarityService similarity) {
            return new UserService(neo4j, similarity);
        }
    }

    /** Stands in for the cached_response table; shared with the test through a static field. */
    static final Map<String, CachedResponse> TABLE = new HashMap<>();

    private static String rowKey(String cacheName, String keyHash) {
        return cacheName + "/" + keyHash;
    }

    @SuppressWarnings("unchecked")
    static CachedResponseRepository fakeRepository(Map<String, CachedResponse> table) {
        CachedResponseRepository repository = mock(CachedResponseRepository.class);
        when(repository.findByCacheNameAndCacheKeyHash(anyString(), anyString())).thenAnswer(call ->
                Optional.ofNullable(table.get(rowKey(call.getArgument(0), call.getArgument(1)))));
        when(repository.save(any(CachedResponse.class))).thenAnswer(call -> {
            CachedResponse row = call.getArgument(0);
            table.put(rowKey(row.getCacheName(), row.getCacheKeyHash()), row);
            return row;
        });
        doAnswer(call -> {
            table.keySet().removeIf(key -> key.startsWith(call.getArgument(0) + "/"));
            return null;
        }).when(repository).deleteByCacheName(anyString());
        doAnswer(call -> table.remove(rowKey(call.getArgument(0), call.getArgument(1)))).when(repository)
                .deleteByCacheNameAndCacheKeyHash(anyString(), anyString());
        return repository;
    }

    private AnnotationConfigApplicationContext context;
    private Neo4jService neo4j;
    private ReviewSimilarityService similarity;
    private UserService users;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void start() {
        TABLE.clear();
        context = new AnnotationConfigApplicationContext();
        TestPropertyValues.of("JINA_API_KEY=test").applyTo(context);
        context.register(TestConfig.class);
        context.refresh();
        neo4j = context.getBean(Neo4jService.class);
        users = context.getBean(UserService.class);
        similarity = context.getBean(ReviewSimilarityService.class);
        reset(neo4j, similarity);
        when(similarity.explain(anyString(), anyString()))
                .thenAnswer(call -> Map.of("similarity", 0.9, "dimensions", 1024L));
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());
    }

    @AfterEach
    void stop() {
        context.close();
    }

    private void verifyPairQueries(int times) {
        verify(similarity, times(times)).explain(anyString(), anyString());
    }

    @Test
    void repeatedExplanationOfTheSamePairHitsTheDatabaseOnce() {
        var first = users.explainSimilarity("a", "b");
        var second = users.explainSimilarity("a", "b");

        assertEquals(0.9, first.get("similarity"));
        assertEquals(first.get("similarity"), second.get("similarity"));
        verifyPairQueries(1);
    }

    @Test
    void otherPairsAndTheReverseOrderAreCachedSeparately() {
        users.explainSimilarity("a", "b");
        users.explainSimilarity("a", "c");
        users.explainSimilarity("b", "a");
        verifyPairQueries(3);
    }

    @SuppressWarnings("unchecked")
    @Test
    void aMissingEmbeddingIsNotCached() {
        when(similarity.explain(anyString(), anyString())).thenReturn(null);

        assertNull(users.explainSimilarity("a", "b"));
        assertNull(users.explainSimilarity("a", "b"));
        verifyPairQueries(2);
    }

    @Test
    void creatingAnEmbeddingClearsTheCachedExplanations() throws Exception {
        users.explainSimilarity("a", "b");
        verifyPairQueries(1);

        users.createUserEmbedding("a"); // a new embedding changes the similarities, so the cache is cleared

        users.explainSimilarity("a", "b");
        verifyPairQueries(2);
    }

    @Test
    void theExplanationSurvivesARestartBecauseItLivesInTheDatabase() {
        users.explainSimilarity("a", "b");
        assertEquals(1, TABLE.size());

        context.close(); // the "restart": a new application context, but the same table
        Map<String, CachedResponse> kept = new HashMap<>(TABLE);
        start();
        TABLE.putAll(kept);

        var again = users.explainSimilarity("a", "b");
        assertEquals(0.9, again.get("similarity"));
        verifyPairQueries(0);
    }

    @Test
    void theCacheIsRegisteredInTheCacheManager() {
        CacheManager manager = context.getBean(CacheManager.class);
        assertNotNull(manager.getCache("similarityExplain"));
    }
}
