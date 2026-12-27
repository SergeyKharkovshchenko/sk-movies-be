package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@SuppressWarnings("unchecked")
class MovieGraphKnowledgeServiceTest {

    private Neo4jService neo4j;
    private ReviewSimilarityService similarity;
    private MovieGraphKnowledgeService service;

    @BeforeEach
    void setUp() {
        neo4j = mock(Neo4jService.class);
        similarity = mock(ReviewSimilarityService.class);
        service = new MovieGraphKnowledgeService(neo4j, similarity);
    }

    @Test
    void nodeIsNullWhenNothingHasThatName() {
        assertEquals(null, service.node("Nope"));
    }

    @Test
    void editMovieRejectsAnEmptyTitleWithoutTouchingTheGraph() {
        assertThrows(IllegalArgumentException.class, () -> service.editMovie("tt1", " ", null, null));
        verify(neo4j, never()).querySingle(anyString(), any(), any());
    }

    @Test
    void editMovieOfUnknownIdIsNotFound() {
        assertThrows(NoSuchElementException.class, () -> service.editMovie("tt404", "X", null, null));
    }

    @Test
    void editReviewRejectsARatingOutsideOneToTen() {
        assertThrows(IllegalArgumentException.class, () -> service.editReview("u", "tt1", 11, null, null));
        assertThrows(IllegalArgumentException.class, () -> service.editReview("u", "tt1", 0, null, null));
    }

    @Test
    void editReviewDropsTheOldVectorAndRebuildsTheUser() throws Exception {
        when(neo4j.querySingle(contains("REMOVE rv.summaryEmbedding"), any(), any())).thenReturn("r1");
        Map<String, Object> out = service.editReview("u1", "tt1", 8, "Great", null);
        assertEquals(true, out.get("embedded"));
        verify(similarity).embedUser("u1");
    }

    @Test
    void editReviewKeepsTheEditWhenTheRebuildFails() throws Exception {
        when(neo4j.querySingle(contains("REMOVE rv.summaryEmbedding"), any(), any())).thenReturn("r1");
        doThrow(new RuntimeException("jina down")).when(similarity).embedUser("u1");
        Map<String, Object> out = service.editReview("u1", "tt1", null, "Great", null);
        assertEquals(false, out.get("embedded"));
        assertEquals("jina down", out.get("embeddingError"));
    }

    @Test
    void editReviewOfUnknownReviewIsNotFoundAndNothingIsEmbedded() throws Exception {
        assertThrows(NoSuchElementException.class, () -> service.editReview("u1", "tt1", 5, null, null));
        verify(similarity, never()).embedUser(anyString());
    }

    @Test
    void editMovieLimitsLongText() {
        when(neo4j.querySingle(contains("SET m.movieTitle"), any(), any())).thenReturn("tt1");
        service.editMovie("tt1", null, null, "x".repeat(5000));
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(neo4j).querySingle(anyString(), params.capture(), any());
        assertEquals(4000, ((String) params.getValue().get("plot")).length());
        assertTrue(params.getValue().containsKey("title"));
        assertFalse(params.getValue().get("title") != null);
    }
}
