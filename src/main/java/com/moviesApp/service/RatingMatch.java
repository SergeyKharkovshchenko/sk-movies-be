package com.moviesApp.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Compares what two users rated, directly and without embeddings. Looks at every movie both users
 * reviewed. The score is {@code 1 - averageGap / 9}, where the gap is the absolute difference of the two
 * ratings (ratings go from 1 to 10, so 9 is the largest possible gap): 100% means identical ratings on
 * all shared movies, 0% means opposite ends of the scale on all of them. Pure, no database access.
 */
final class RatingMatch {

    static final double MAX_GAP = 9.0;

    private RatingMatch() {
    }

    /**
     * @param mine   movieId to rating for the first user
     * @param theirs movieId to rating for the second user
     * @return {@code sharedMovieCount}, {@code avgRatingGap} and {@code ratingMatch} (0..1); the last two
     *         are absent when the users share no movie, so there is nothing to compare
     */
    static Map<String, Object> compare(Map<String, Integer> mine, Map<String, Integer> theirs) {
        int shared = 0;
        double gapSum = 0;
        for (Map.Entry<String, Integer> entry : mine.entrySet()) {
            Integer other = theirs.get(entry.getKey());
            if (other != null) {
                shared++;
                gapSum += Math.abs(entry.getValue() - other);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sharedMovieCount", shared);
        if (shared > 0) {
            double avgGap = gapSum / shared;
            result.put("avgRatingGap", avgGap);
            result.put("ratingMatch", Math.max(0, 1 - avgGap / MAX_GAP));
        }
        return result;
    }
}
