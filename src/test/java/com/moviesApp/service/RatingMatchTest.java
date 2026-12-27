package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;

import org.junit.jupiter.api.Test;

class RatingMatchTest {

    @Test
    void identicalRatingsScoreOne() {
        Map<String, Object> r = RatingMatch.compare(Map.of("a", 9, "b", 10), Map.of("a", 9, "b", 10));
        assertEquals(2, r.get("sharedMovieCount"));
        assertEquals(0.0, (double) r.get("avgRatingGap"), 1e-9);
        assertEquals(1.0, (double) r.get("ratingMatch"), 1e-9);
    }

    @Test
    void scoreIsOneMinusAverageGapOverNine() {
        // gaps 1 and 0 -> average 0.5 -> 1 - 0.5/9
        Map<String, Object> r = RatingMatch.compare(Map.of("a", 9, "b", 6), Map.of("a", 10, "b", 6));
        assertEquals(0.5, (double) r.get("avgRatingGap"), 1e-9);
        assertEquals(1 - 0.5 / 9, (double) r.get("ratingMatch"), 1e-9);
    }

    @Test
    void oppositeEndsOfTheScaleScoreZero() {
        Map<String, Object> r = RatingMatch.compare(Map.of("a", 1), Map.of("a", 10));
        assertEquals(0.0, (double) r.get("ratingMatch"), 1e-9);
    }

    @Test
    void onlySharedMoviesCount() {
        Map<String, Object> r = RatingMatch.compare(Map.of("a", 10, "x", 1), Map.of("a", 10, "y", 5));
        assertEquals(1, r.get("sharedMovieCount"));
        assertEquals(1.0, (double) r.get("ratingMatch"), 1e-9);
    }

    @Test
    void noSharedMovieMeansNoScore() {
        Map<String, Object> r = RatingMatch.compare(Map.of("a", 10), Map.of("b", 10));
        assertEquals(0, r.get("sharedMovieCount"));
        assertFalse(r.containsKey("ratingMatch"));
        assertFalse(r.containsKey("avgRatingGap"));
    }
}
