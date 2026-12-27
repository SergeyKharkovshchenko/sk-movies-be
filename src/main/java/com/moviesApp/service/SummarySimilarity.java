package com.moviesApp.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Similarity of two users from the vectors of their reviews, movie by movie. A review vector is the
 * embedding of "title: summary (opinion)" minus the embedding of the title alone, so what is left is what
 * the review says about the movie, not which movie it is. Two users are compared only on movies both
 * reviewed: the cosine similarity of their two review vectors for each such movie, averaged. Pure, no
 * database access.
 */
final class SummarySimilarity {

    /** One review of one movie. {@code vector} is already the title-free review vector. */
    record Row(String movieId, String movieTitle, String summary, int rating, float[] vector) {
    }

    /** How two users' reviews of one movie compare. */
    record MovieMatch(String movieId, String movieTitle, int rating, int otherRating, String summary,
            String otherSummary, double similarity) {
    }

    record Comparison(double similarity, List<MovieMatch> perMovie) {
    }

    private SummarySimilarity() {
    }

    static double cosine(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("vectors differ in length: " + a.length + " and " + b.length);
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    /** The movies both users reviewed, each compared, and the mean over them (0 when none is shared). */
    static Comparison compare(List<Row> mine, List<Row> theirs) {
        Map<String, Row> theirsByMovie = new LinkedHashMap<>();
        for (Row row : theirs) {
            theirsByMovie.putIfAbsent(row.movieId(), row);
        }
        List<MovieMatch> perMovie = new ArrayList<>();
        double sum = 0;
        for (Row row : mine) {
            Row other = theirsByMovie.get(row.movieId());
            if (other == null) {
                continue;
            }
            double similarity = cosine(row.vector(), other.vector());
            sum += similarity;
            perMovie.add(new MovieMatch(row.movieId(), row.movieTitle(), row.rating(), other.rating(),
                    row.summary(), other.summary(), similarity));
        }
        perMovie.sort(Comparator.comparing(MovieMatch::movieTitle));
        return new Comparison(perMovie.isEmpty() ? 0 : sum / perMovie.size(), perMovie);
    }

    /** One user's similarity to the target, best first. */
    record Ranked(String userId, double similarity) {
    }

    /** The other users ranked by similarity to {@code target}; users with no movie in common are left out. */
    static List<Ranked> rank(String target, Map<String, List<Row>> rowsByUser, int limit) {
        List<Row> mine = rowsByUser.get(target);
        if (mine == null) {
            return List.of();
        }
        List<Ranked> ranked = new ArrayList<>();
        for (Map.Entry<String, List<Row>> entry : rowsByUser.entrySet()) {
            if (entry.getKey().equals(target)) {
                continue;
            }
            Comparison comparison = compare(mine, entry.getValue());
            if (!comparison.perMovie().isEmpty()) {
                ranked.add(new Ranked(entry.getKey(), comparison.similarity()));
            }
        }
        ranked.sort(Comparator.comparingDouble(Ranked::similarity).reversed().thenComparing(Ranked::userId));
        return ranked.size() > limit ? ranked.subList(0, Math.max(0, limit)) : ranked;
    }
}
