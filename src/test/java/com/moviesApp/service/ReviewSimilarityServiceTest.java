package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@SuppressWarnings("unchecked")
class ReviewSimilarityServiceTest {

    private Neo4jService neo4j;
    private List<List<String>> embedded;
    private ReviewSimilarityService service;

    @BeforeEach
    void setUp() {
        neo4j = mock(Neo4jService.class);
        embedded = new ArrayList<>();
        // a fake embedder: the vector of a text is {length, 1}, so title texts and review texts differ
        ReviewTextEmbedder embedder = texts -> {
            embedded.add(texts);
            return texts.stream().map(t -> new float[] { t.length(), 1 }).toList();
        };
        service = new ReviewSimilarityService(neo4j, embedder);
    }

    private static Map<String, Object> review(String id, String title, int rating, String summary) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("title", title);
        row.put("rating", rating);
        row.put("summary", summary);
        row.put("text", "");
        return row;
    }

    @Test
    void embedsReviewTextsThenTitlesWithoutTheUserNameAndStoresTheDifference() throws Exception {
        when(neo4j.queryList(contains("RETURN elementId(rv)"), any(Map.class), any(Function.class)))
                .thenReturn(List.of(review("r1", "Alpha", 9, "great"), review("r2", "Beta", 2, "bad")));
        when(neo4j.querySingle(contains("SET rv.summaryEmbedding"), any(Map.class), any(Function.class)))
                .thenReturn(2L);

        Map<String, Object> result = service.embedUser("ur123");

        assertEquals(List.of("Alpha: great (loved it)", "Beta: bad (hated it)", "Alpha", "Beta"), embedded.get(0));
        assertTrue(embedded.get(0).stream().noneMatch(t -> t.contains("ur123")), "the user id is never embedded");
        assertEquals(Map.of("userId", "ur123", "embeddingDim", 2L, "movieCount", 2L), result);

        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(neo4j).querySingle(contains("SET rv.summaryEmbedding"), params.capture(), any(Function.class));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) params.getValue().get("rows");
        // review vector {len("Alpha: great (loved it)")=23, 1} minus title vector {5, 1} = {18, 0}
        assertEquals(List.of(18.0, 0.0), rows.get(0).get("vector"));
        assertEquals("r1", rows.get(0).get("id"));
    }

    @Test
    void aUserWithoutReviewsCannotBeEmbedded() {
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());

        assertThrows(IllegalArgumentException.class, () -> service.embedUser("nobody"));
        verify(neo4j, never()).querySingle(anyString(), any(Map.class), any(Function.class));
    }

    @Test
    void hasEmbeddingNeedsEveryReviewEmbedded() {
        when(neo4j.querySingle(contains("count(rv.summaryEmbedding)"), any(Map.class), any(Function.class)))
                .thenReturn(Map.of("total", 10L, "embedded", 10L))
                .thenReturn(Map.of("total", 10L, "embedded", 4L))
                .thenReturn(Map.of("total", 10L, "embedded", 0L))
                .thenReturn(null);

        assertTrue(service.hasEmbedding("a"));
        assertFalse(service.hasEmbedding("b"), "only some reviews are embedded");
        assertFalse(service.hasEmbedding("c"));
        assertFalse(service.hasEmbedding("d"), "unknown user");
    }

    @Test
    void explainNeedsBothUsersEmbedded() {
        when(neo4j.queryList(contains("rv.summaryEmbedding IS NOT NULL"), any(Map.class), any(Function.class)))
                .thenReturn(List.of());

        assertEquals(null, service.explain("a", "b"));
    }

    @Test
    void minusSubtractsPerDimension() {
        assertEquals(List.of(2.0f, -1.0f),
                List.of(ReviewSimilarityService.minus(new float[] { 3, 0 }, new float[] { 1, 1 })[0],
                        ReviewSimilarityService.minus(new float[] { 3, 0 }, new float[] { 1, 1 })[1]));
    }
}
