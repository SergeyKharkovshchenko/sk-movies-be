package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.moviesApp.entities.User;

@SuppressWarnings("unchecked")
class TestUserServiceTest {

    private Neo4jService neo4j;
    private ReviewSimilarityService similarity;
    private TestUserService service;

    @BeforeEach
    void setUp() {
        neo4j = mock(Neo4jService.class);
        similarity = mock(ReviewSimilarityService.class);
        service = new TestUserService(neo4j, similarity);
    }

    private static List<Map<String, Object>> oneReview() {
        return List.of(Map.of("movieId", "tt1", "rating", 7, "summary", "ok", "text", "fine"));
    }

    @Test
    void refusesToTouchARealUserCalledTestUser() {
        // a user with this id exists that is not marked as a test user
        when(neo4j.exists(anyString(), any(Map.class))).thenReturn(true);

        var e = assertThrows(IllegalArgumentException.class, () -> service.create(oneReview()));

        assertTrue(e.getMessage().contains("not a test user"));
        verify(neo4j, never()).querySingle(anyString(), any(Map.class), any(Function.class));
    }

    @Test
    void refusesUnknownMovies() {
        when(neo4j.exists(anyString(), any(Map.class))).thenReturn(false);
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class))).thenReturn(0L);

        var e = assertThrows(IllegalArgumentException.class, () -> service.create(oneReview()));

        assertEquals("One of the movies does not exist", e.getMessage());
    }

    @Test
    void invalidInputNeverReachesTheDatabase() {
        assertThrows(IllegalArgumentException.class, () -> service.create(List.of()));
        verify(neo4j, never()).exists(anyString(), any(Map.class));
        verify(neo4j, never()).querySingle(anyString(), any(Map.class), any(Function.class));
    }

    @Test
    void createReplacesTheEarlierTestUserAndStoresTheReviews() {
        when(neo4j.exists(anyString(), any(Map.class))).thenReturn(false);
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class)))
                .thenReturn(1L) // known movies
                .thenReturn(0L) // delete: nothing before
                .thenReturn(1L); // created

        var result = service.create(oneReview());

        assertEquals(1L, result.get("reviews"));
        ArgumentCaptor<String> queries = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(neo4j, times(3)).querySingle(queries.capture(), params.capture(), any(Function.class));
        assertTrue(queries.getAllValues().get(1).contains("testUser: true"), "delete only matches test users");
        assertTrue(queries.getAllValues().get(2).contains("testUser: true"), "created nodes are marked");
        Map<String, Object> createParams = params.getAllValues().get(2);
        assertEquals("test_user", createParams.get("userId"));
        assertEquals("test_user_review_tt1", ((List<Map<String, Object>>) createParams.get("reviews")).get(0).get("reviewId"));
    }

    @Test
    void deleteIsLimitedToMarkedNodesAndReportsTheCount() {
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class))).thenReturn(4L);

        var result = service.delete();

        assertEquals(4L, result.get("deleted"));
        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(neo4j).querySingle(query.capture(), any(Map.class), any(Function.class));
        assertTrue(query.getValue().contains("{userId: $userId, testUser: true}"));
        assertTrue(query.getValue().contains("Review {testUser: true}"));
    }

    @Test
    void deleteWithoutATestUserDeletesNothing() {
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class))).thenReturn(null);
        assertEquals(0L, service.delete().get("deleted"));
    }

    @Test
    void topUsersLimitIsClamped() {
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);

        service.topUsers(List.of("tt1"), 10_000);
        service.topUsers(List.of("tt1"), 0);

        verify(neo4j, times(2)).queryList(anyString(), params.capture(), any(Function.class));
        assertEquals(50, params.getAllValues().get(0).get("limit"));
        assertEquals(1, params.getAllValues().get(1).get("limit"));
    }

    @Test
    void theUserListAlwaysIncludesTheTestUser() {
        UserService users = new UserService(neo4j, similarity);
        User top = new User();
        top.setUserId("ur1");
        top.setNumberOfReviews(14);
        User test = new User();
        test.setUserId("test_user");
        test.setNumberOfReviews(10);
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of(top));
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class))).thenReturn(test);

        var list = users.getAllUsers();

        assertEquals(List.of("ur1", "test_user"), list.stream().map(User::getUserId).toList());
    }

    @Test
    void createEmbedsTheNewReviewsAndReportsIt() throws Exception {
        when(neo4j.exists(anyString(), any(Map.class))).thenReturn(false);
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class)))
                .thenReturn(1L) // known movies
                .thenReturn(0L) // deleted
                .thenReturn(1L); // created

        Map<String, Object> result = service.create(oneReview());

        verify(similarity).embedUser("test_user");
        assertEquals(true, result.get("embedded"));
    }

    @Test
    void aFailedEmbeddingKeepsTheUserAndSaysWhy() throws Exception {
        when(neo4j.exists(anyString(), any(Map.class))).thenReturn(false);
        when(neo4j.querySingle(anyString(), any(Map.class), any(Function.class)))
                .thenReturn(1L).thenReturn(0L).thenReturn(1L);
        when(similarity.embedUser("test_user")).thenThrow(new IllegalStateException("Jina failed 402"));

        Map<String, Object> result = service.create(oneReview());

        assertEquals(1L, result.get("reviews"));
        assertEquals(false, result.get("embedded"));
        assertTrue(String.valueOf(result.get("embeddingError")).contains("402"));
    }
}
