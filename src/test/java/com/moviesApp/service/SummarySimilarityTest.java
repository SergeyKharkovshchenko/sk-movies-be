package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.moviesApp.service.SummarySimilarity.Comparison;
import com.moviesApp.service.SummarySimilarity.Row;

class SummarySimilarityTest {

    private static Row row(String movieId, int rating, float... vector) {
        return new Row(movieId, "Movie " + movieId, "summary " + movieId, rating, vector);
    }

    @Test
    void cosineOfParallelOrthogonalAndOppositeVectors() {
        assertEquals(1.0, SummarySimilarity.cosine(new float[] { 1, 2 }, new float[] { 2, 4 }), 1e-9);
        assertEquals(0.0, SummarySimilarity.cosine(new float[] { 1, 0 }, new float[] { 0, 1 }), 1e-9);
        assertEquals(-1.0, SummarySimilarity.cosine(new float[] { 1, 0 }, new float[] { -3, 0 }), 1e-9);
    }

    @Test
    void aZeroVectorIsSimilarToNothing() {
        assertEquals(0.0, SummarySimilarity.cosine(new float[] { 0, 0 }, new float[] { 1, 1 }));
    }

    @Test
    void vectorsOfDifferentLengthAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> SummarySimilarity.cosine(new float[] { 1 }, new float[] { 1, 2 }));
    }

    @Test
    void comparesOnlyMoviesBothReviewedAndAveragesTheirSimilarity() {
        List<Row> a = List.of(row("m1", 9, 1, 0), row("m2", 9, 1, 0), row("only-a", 5, 1, 1));
        List<Row> b = List.of(row("m2", 2, 0, 1), row("m1", 9, 1, 0), row("only-b", 5, 1, 1));

        Comparison comparison = SummarySimilarity.compare(a, b);

        assertEquals(2, comparison.perMovie().size());
        assertEquals(0.5, comparison.similarity(), 1e-9); // (1 + 0) / 2
        assertEquals("m1", comparison.perMovie().get(0).movieId());
        assertEquals(1.0, comparison.perMovie().get(0).similarity(), 1e-9);
        assertEquals(2, comparison.perMovie().get(1).otherRating());
    }

    @Test
    void noSharedMovieMeansNoSimilarity() {
        Comparison comparison = SummarySimilarity.compare(List.of(row("a", 5, 1, 0)), List.of(row("b", 5, 1, 0)));
        assertTrue(comparison.perMovie().isEmpty());
        assertEquals(0.0, comparison.similarity());
    }

    @Test
    void ranksOtherUsersBestFirstAndLeavesOutTheTargetAndStrangers() {
        Map<String, List<Row>> users = Map.of(
                "me", List.of(row("m", 9, 1, 0)),
                "close", List.of(row("m", 9, 1, 0.1f)),
                "far", List.of(row("m", 2, 0, 1)),
                "stranger", List.of(row("other", 9, 1, 0)));

        var ranked = SummarySimilarity.rank("me", users, 10);

        assertEquals(List.of("close", "far"), ranked.stream().map(SummarySimilarity.Ranked::userId).toList());
        assertTrue(ranked.get(0).similarity() > ranked.get(1).similarity());
        assertEquals(1, SummarySimilarity.rank("me", users, 1).size());
        assertTrue(SummarySimilarity.rank("nobody", users, 10).isEmpty());
    }

    @Test
    void sameOpinionsGiveTheSameScoreWhateverTheUsersAreCalled() {
        // the user id never enters a vector, so renaming a user cannot change the similarity
        Map<String, List<Row>> byName = Map.of("alice", List.of(row("m", 9, 1, 2)), "bob", List.of(row("m", 9, 1, 2.5f)));
        Map<String, List<Row>> renamed = Map.of("zed", byName.get("alice"), "aaa", byName.get("bob"));
        assertEquals(SummarySimilarity.rank("alice", byName, 5).get(0).similarity(),
                SummarySimilarity.rank("zed", renamed, 5).get(0).similarity(), 1e-12);
    }
}
