package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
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
import com.moviesApp.repositories.CachedResponseRepository;

/** The similarity explanation is cached per user pair and cleared when an embedding changes. */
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
            return mock(CachedResponseRepository.class);
        }

        @Bean
        Neo4jService neo4jService() {
            return mock(Neo4jService.class);
        }

        @Bean
        UserService userService(Neo4jService neo4j) {
            return new UserService(neo4j);
        }
    }

    private AnnotationConfigApplicationContext context;
    private Neo4jService neo4j;
    private UserService users;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void start() {
        context = new AnnotationConfigApplicationContext();
        TestPropertyValues.of("JINA_API_KEY=test").applyTo(context);
        context.register(TestConfig.class);
        context.refresh();
        neo4j = context.getBean(Neo4jService.class);
        users = context.getBean(UserService.class);
        reset(neo4j);
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class)))
                .thenReturn(Map.of("similarity", 0.9, "dimensions", 1024L));
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @SuppressWarnings("unchecked")
    private void verifyPairQueries(int times) {
        verify(neo4j, times(times)).querySingle(anyString(), any(Map.class), any(Function.class));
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
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class))).thenReturn(null);

        assertNull(users.explainSimilarity("a", "b"));
        assertNull(users.explainSimilarity("a", "b"));
        verifyPairQueries(2);
    }

    @Test
    void creatingAnEmbeddingClearsTheCachedExplanations() throws Exception {
        users.explainSimilarity("a", "b");
        verifyPairQueries(1);

        users.createRatingsEmbeddingSafe3("a"); // fails inside (no movies in the mock) but still counts as a change

        users.explainSimilarity("a", "b");
        verifyPairQueries(2);
    }

    @Test
    void theCacheIsRegisteredInTheCacheManager() {
        CacheManager manager = context.getBean(CacheManager.class);
        assertNotNull(manager.getCache("similarityExplain"));
    }
}
