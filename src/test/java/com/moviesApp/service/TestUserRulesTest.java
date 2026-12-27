package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class TestUserRulesTest {

    private static Map<String, Object> review(String movieId, Object rating, String summary, String text) {
        return Map.of("movieId", movieId, "rating", rating, "summary", summary, "text", text);
    }

    private static String message(List<Map<String, Object>> reviews) {
        return assertThrows(IllegalArgumentException.class, () -> TestUserRules.clean(reviews)).getMessage();
    }

    @Test
    void cleansAndNumbersTheReviews() {
        var cleaned = TestUserRules.clean(List.of(review(" tt1 ", 8, "  Good ", " Nice film ")));

        assertEquals(1, cleaned.size());
        assertEquals("tt1", cleaned.get(0).get("movieId"));
        assertEquals("test_user_review_tt1", cleaned.get(0).get("reviewId"));
        assertEquals(8, cleaned.get(0).get("rating"));
        assertEquals("Good", cleaned.get(0).get("summary"));
        assertEquals("Nice film", cleaned.get(0).get("text"));
    }

    @Test
    void textsMayBeEmpty() {
        var cleaned = TestUserRules.clean(List.of(Map.of("movieId", "tt1", "rating", 5)));
        assertEquals("", cleaned.get(0).get("summary"));
        assertEquals("", cleaned.get(0).get("text"));
    }

    @Test
    void needsAtLeastOneReview() {
        assertEquals("Rate at least one movie first", message(List.of()));
        assertEquals("Rate at least one movie first", message(null));
    }

    @Test
    void ratingMustBeAWholeNumberFromOneToTen() {
        for (Object bad : new Object[] { 0, 11, -3, 5.5, "7", null }) {
            var reviews = new ArrayList<Map<String, Object>>();
            var row = new java.util.HashMap<String, Object>();
            row.put("movieId", "tt1");
            row.put("rating", bad);
            reviews.add(row);
            assertEquals("The rating of tt1 must be a whole number from 1 to 10", message(reviews), String.valueOf(bad));
        }
        assertEquals(10, TestUserRules.clean(List.of(review("tt1", 10.0, "", ""))).get(0).get("rating"));
    }

    @Test
    void rejectsDuplicateMoviesAndMissingMovieIds() {
        assertEquals("Movie tt1 is rated twice", message(List.of(review("tt1", 5, "", ""), review("tt1", 6, "", ""))));
        assertEquals("Every review needs a movie", message(List.of(review("  ", 5, "", ""))));
    }

    @Test
    void limitsCountAndLength() {
        var many = new ArrayList<Map<String, Object>>();
        for (int i = 0; i <= TestUserRules.MAX_REVIEWS; i++) {
            many.add(review("tt" + i, 5, "", ""));
        }
        assertEquals("At most 10 reviews are allowed", message(many));
        assertEquals("A review summary is limited to 200 characters",
                message(List.of(review("tt1", 5, "x".repeat(201), ""))));
        assertEquals("A review text is limited to 5000 characters",
                message(List.of(review("tt1", 5, "", "x".repeat(5001)))));
    }
}
