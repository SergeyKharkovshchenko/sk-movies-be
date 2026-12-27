package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@SuppressWarnings("unchecked")
class CommentsServiceTest {

    @Test
    void reviewsOfAMovieComeFromTheReviewUserLinkSoTestUserIsIncluded() {
        Neo4jService neo4j = mock(Neo4jService.class);
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());

        new CommentsService(neo4j).getCommentsByMovieId("tt1");

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(neo4j).queryList(query.capture(), any(Map.class), any(Function.class));
        assertTrue(query.getValue().contains("USERS_NEO4J.CSV"), query.getValue());
        assertFalse(query.getValue().contains("UserReview"), "the UserReview junction would hide test_user");
        assertEquals(1, query.getAllValues().size());
    }
}
