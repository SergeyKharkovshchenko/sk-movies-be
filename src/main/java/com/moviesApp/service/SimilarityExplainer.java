package com.moviesApp.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure comparison of the movies two users' profile embeddings were built from. No database access, so
 * it can be tested on its own. A movie is a map with {@code movieId}, {@code movieTitle}, {@code rating}
 * and {@code genres} (list of names).
 */
final class SimilarityExplainer {

    private SimilarityExplainer() {
    }

    /** Movies both users have among their profile movies, with each user's rating. */
    static List<Map<String, Object>> sharedMovies(List<Map<String, Object>> mine, List<Map<String, Object>> theirs) {
        Map<Object, Map<String, Object>> theirsById = new LinkedHashMap<>();
        for (Map<String, Object> movie : theirs) {
            theirsById.putIfAbsent(movie.get("movieId"), movie);
        }
        List<Map<String, Object>> shared = new ArrayList<>();
        for (Map<String, Object> movie : mine) {
            Map<String, Object> other = theirsById.get(movie.get("movieId"));
            if (other != null) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("movieId", movie.get("movieId"));
                row.put("movieTitle", movie.get("movieTitle"));
                row.put("rating", movie.get("rating"));
                row.put("otherRating", other.get("rating"));
                shared.add(row);
            }
        }
        return shared;
    }

    /**
     * Genres that occur in both users' profile movies, with how many movies of each user have the genre,
     * ordered by the smaller of the two counts (the strongest overlap first), then by name.
     */
    static List<Map<String, Object>> sharedGenres(List<Map<String, Object>> mine, List<Map<String, Object>> theirs) {
        Map<String, Integer> a = genreCounts(mine);
        Map<String, Integer> b = genreCounts(theirs);
        List<Map<String, Object>> shared = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : a.entrySet()) {
            Integer other = b.get(entry.getKey());
            if (other != null) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("genre", entry.getKey());
                row.put("count", entry.getValue());
                row.put("otherCount", other);
                shared.add(row);
            }
        }
        shared.sort(Comparator
                .comparingInt((Map<String, Object> g) -> -Math.min((Integer) g.get("count"), (Integer) g.get("otherCount")))
                .thenComparing(g -> (String) g.get("genre")));
        return shared;
    }

    private static Map<String, Integer> genreCounts(List<Map<String, Object>> movies) {
        Map<String, Integer> counts = new TreeMap<>();
        for (Map<String, Object> movie : movies) {
            Object genres = movie.get("genres");
            if (genres instanceof List<?> list) {
                for (Object genre : list) {
                    counts.merge(String.valueOf(genre), 1, Integer::sum);
                }
            }
        }
        return counts;
    }
}
