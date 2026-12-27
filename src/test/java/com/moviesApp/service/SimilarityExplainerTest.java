package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SimilarityExplainerTest {

    private static Map<String, Object> movie(String id, int rating, String... genres) {
        return Map.of("movieId", id, "movieTitle", "Title " + id, "rating", rating, "genres", List.of(genres));
    }

    @Test
    void sharedMoviesCarryBothRatings() {
        var mine = List.of(movie("a", 9, "Drama"), movie("b", 7, "Crime"));
        var theirs = List.of(movie("b", 5, "Crime"), movie("c", 8, "Drama"));

        var shared = SimilarityExplainer.sharedMovies(mine, theirs);

        assertEquals(1, shared.size());
        assertEquals("b", shared.get(0).get("movieId"));
        assertEquals(7, shared.get(0).get("rating"));
        assertEquals(5, shared.get(0).get("otherRating"));
    }

    @Test
    void noOverlapGivesNoSharedMovies() {
        assertTrue(SimilarityExplainer.sharedMovies(List.of(movie("a", 1)), List.of(movie("z", 1))).isEmpty());
        assertTrue(SimilarityExplainer.sharedMovies(List.of(), List.of()).isEmpty());
    }

    @Test
    void sharedGenresAreCountedPerUserAndStrongestFirst() {
        var mine = List.of(movie("a", 9, "Drama", "Crime"), movie("b", 7, "Drama"), movie("c", 7, "Western"));
        var theirs = List.of(movie("x", 8, "Crime"), movie("y", 8, "Drama"), movie("z", 8, "Drama"), movie("w", 8, "Drama"));

        var shared = SimilarityExplainer.sharedGenres(mine, theirs);

        assertEquals(2, shared.size()); // Western is not shared
        assertEquals("Drama", shared.get(0).get("genre")); // min(2,3)=2 beats min(1,1)=1
        assertEquals(2, shared.get(0).get("count"));
        assertEquals(3, shared.get(0).get("otherCount"));
        assertEquals("Crime", shared.get(1).get("genre"));
    }

    @Test
    void moviesWithoutGenresAreIgnored() {
        var noGenres = Map.<String, Object>of("movieId", "a", "movieTitle", "A", "rating", 1);
        assertTrue(SimilarityExplainer.sharedGenres(List.of(noGenres), List.of(movie("b", 1, "Drama"))).isEmpty());
    }
}
