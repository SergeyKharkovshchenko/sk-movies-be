package com.moviesApp.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MovieServiceTest {

    @SuppressWarnings("unchecked")
    private int limitSent(java.util.function.Consumer<MovieService> call) {
        Neo4jService neo4j = mock(Neo4jService.class);
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());
        call.accept(new MovieService(neo4j));

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(neo4j, org.mockito.Mockito.atLeastOnce()).queryList(query.capture(), params.capture(), any(Function.class));
        assertTrue(query.getValue().endsWith("LIMIT $limit"), "limit must be a query parameter");
        return ((Number) params.getValue().get("limit")).intValue();
    }

    @Test
    void defaultsToTwenty() {
        assertEquals(20, limitSent(MovieService::getAllMovies));
    }

    @Test
    void usesTheRequestedLimit() {
        assertEquals(50, limitSent(s -> s.getAllMovies(50)));
    }

    @Test
    void clampsToTheAllowedRange() {
        assertEquals(MovieService.MAX_LIMIT, limitSent(s -> s.getAllMovies(100_000)));
        assertEquals(1, limitSent(s -> s.getAllMovies(0)));
        assertEquals(1, limitSent(s -> s.getAllMovies(-5)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> paramsSentFor(String genre) {
        Neo4jService neo4j = mock(Neo4jService.class);
        when(neo4j.queryList(anyString(), any(Map.class), any(Function.class))).thenReturn(List.of());
        new MovieService(neo4j).getAllMovies(20, genre);

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(neo4j, org.mockito.Mockito.atLeastOnce()).queryList(query.capture(), params.capture(), any(Function.class));
        assertTrue(query.getValue().contains("$genre"), "genre must be a query parameter, never concatenated");
        assertTrue(query.getValue().endsWith("LIMIT $limit"));
        return params.getValue();
    }

    @Test
    void noGenreMeansNoFilter() {
        assertEquals("", paramsSentFor(null).get("genre"));
        assertEquals("", paramsSentFor("  ").get("genre"));
        assertEquals("", paramsSentFor("all").get("genre"));
        assertEquals("", paramsSentFor("ALL").get("genre"));
    }

    @Test
    void genreIsPassedAsTrimmedParameter() {
        assertEquals("Comedy", paramsSentFor(" Comedy ").get("genre"));
        assertEquals("Drama'; MATCH (n) DETACH DELETE n //", paramsSentFor("Drama'; MATCH (n) DETACH DELETE n //").get("genre"));
    }

    @SuppressWarnings("unchecked")
    private MovieService serviceWithMovies(Neo4jService neo4j, List<Map<String, Object>> movies) {
        when(neo4j.queryList(org.mockito.ArgumentMatchers.contains("RETURN m.movieId AS movieId, m.duration"), any(Map.class),
                any(Function.class))).thenReturn(movies);
        return new MovieService(neo4j);
    }

    @SuppressWarnings("unchecked")
    @Test
    void refreshDurationsRepairsOnlyMoviesWithoutARuntime() {
        Neo4jService neo4j = mock(Neo4jService.class);
        MovieService service = serviceWithMovies(neo4j, List.of(
                Map.of("movieId", "tt1", "duration", " mob boss Marsellus Wallace (Ving Rhames)."),
                Map.of("movieId", "tt2", "duration", "98 min"),
                Map.of("movieId", "tt3", "duration", " Batman"),
                Map.of("movieId", "tt4", "duration", "")));
        List<String> asked = new java.util.ArrayList<>();

        Map<String, Object> result = service.refreshDurations(id -> {
            asked.add(id);
            return switch (id) {
                case "tt1" -> "154 min";
                case "tt3" -> "N/A";
                default -> throw new IllegalStateException("OMDb: Incorrect IMDb ID.");
            };
        });

        assertEquals(List.of("tt1", "tt3", "tt4"), asked, "a movie that already has a runtime is not asked");
        assertEquals(4, result.get("checked"));
        assertEquals(1, result.get("alreadyValid"));
        assertEquals(List.of(Map.of("movieId", "tt1", "duration", "154 min")), result.get("updated"));
        List<Map<String, Object>> failed = (List<Map<String, Object>>) result.get("failed");
        assertEquals(List.of("tt3", "tt4"), failed.stream().map(f -> f.get("movieId")).toList());
        verify(neo4j, org.mockito.Mockito.times(1)).querySingle(
                org.mockito.ArgumentMatchers.contains("SET m.duration"),
                org.mockito.ArgumentMatchers.eq(Map.of("movieId", "tt1", "duration", "154 min")),
                any(Function.class));
    }

    @Test
    void refreshDurationsLeavesValidDataUntouched() {
        Neo4jService neo4j = mock(Neo4jService.class);
        MovieService service = serviceWithMovies(neo4j, List.of(Map.of("movieId", "tt2", "duration", "98 min")));

        Map<String, Object> result = service.refreshDurations(id -> {
            throw new AssertionError("must not call OMDb");
        });

        assertEquals(1, result.get("alreadyValid"));
        assertEquals(List.of(), result.get("updated"));
        verify(neo4j, org.mockito.Mockito.never()).querySingle(anyString(), any(Map.class), any(Function.class));
    }

    @Test
    void titleKeyMatchesAMovieTitleWithItsImportSlug() {
        assertEquals(MovieService.titleKey("The Godfather Part II"), MovieService.titleKey("The_Godfather:_Part_II"));
        assertEquals(MovieService.titleKey("Il buono, il brutto, il cattivo"),
                MovieService.titleKey("Il_buono,_il_brutto,_il_cattivo"));
        assertEquals("", MovieService.titleKey(null));
    }
}
