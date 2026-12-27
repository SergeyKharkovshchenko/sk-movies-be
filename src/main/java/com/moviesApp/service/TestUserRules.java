package com.moviesApp.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validation of the reviews submitted for the test user. Pure, so it can be tested without a database. */
final class TestUserRules {

    static final String TEST_USER_ID = "test_user";
    static final int MAX_REVIEWS = 10;
    static final int MAX_SUMMARY = 200;
    static final int MAX_TEXT = 5000;

    private TestUserRules() {
    }

    /**
     * Checks the submitted reviews and returns them cleaned: movie id and texts trimmed, one review per
     * movie, rating 1..10 as an integer, blank texts allowed.
     *
     * @throws IllegalArgumentException with a message fit to show to the user
     */
    static List<Map<String, Object>> clean(List<Map<String, Object>> submitted) {
        if (submitted == null || submitted.isEmpty()) {
            throw new IllegalArgumentException("Rate at least one movie first");
        }
        if (submitted.size() > MAX_REVIEWS) {
            throw new IllegalArgumentException("At most " + MAX_REVIEWS + " reviews are allowed");
        }
        List<Map<String, Object>> cleaned = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> review : submitted) {
            String movieId = text(review.get("movieId")).trim();
            if (movieId.isEmpty()) {
                throw new IllegalArgumentException("Every review needs a movie");
            }
            if (!seen.add(movieId)) {
                throw new IllegalArgumentException("Movie " + movieId + " is rated twice");
            }
            int rating = rating(review.get("rating"), movieId);
            String summary = text(review.get("summary")).strip();
            String body = text(review.get("text")).strip();
            if (summary.length() > MAX_SUMMARY) {
                throw new IllegalArgumentException("A review summary is limited to " + MAX_SUMMARY + " characters");
            }
            if (body.length() > MAX_TEXT) {
                throw new IllegalArgumentException("A review text is limited to " + MAX_TEXT + " characters");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("movieId", movieId);
            row.put("reviewId", TEST_USER_ID + "_review_" + movieId);
            row.put("rating", rating);
            row.put("summary", summary);
            row.put("text", body);
            cleaned.add(row);
        }
        return cleaned;
    }

    private static int rating(Object value, String movieId) {
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            int rating = n.intValue();
            if (rating >= 1 && rating <= 10) {
                return rating;
            }
        }
        throw new IllegalArgumentException("The rating of " + movieId + " must be a whole number from 1 to 10");
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
