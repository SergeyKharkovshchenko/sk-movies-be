package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@SuppressWarnings("unchecked")
class MovieGraphEditorServiceTest {

    private Neo4jService neo4j;
    private MovieGraphKnowledgeService graph;
    private MovieGraphEditorService service;

    @BeforeEach
    void setUp() {
        neo4j = mock(Neo4jService.class);
        graph = mock(MovieGraphKnowledgeService.class);
        service = new MovieGraphEditorService(neo4j, graph);
    }

    /** The movie "Heat" exists with id tt1; nothing else does. */
    private void heatExists() {
        when(neo4j.querySingle(contains("RETURN m.movieId AS id"), any(Map.class), any(Function.class))).thenReturn("tt1");
    }

    @Test
    void unknownNodeIsNotFound() {
        assertThrows(java.util.NoSuchElementException.class, () -> service.node("Nope"));
    }

    @Test
    void onlyGenreRelationsCanBeAdded() {
        assertThrows(IllegalArgumentException.class, () -> service.addRelation("ur1", "REVIEWED", "Heat"));
        assertThrows(IllegalArgumentException.class, () -> service.addRelation("Heat", "LIKES", "Drama"));
    }

    @Test
    void aGenreRelationNeedsAMovieAndAGenre() {
        assertThrows(IllegalArgumentException.class, () -> service.addRelation("Drama", "HAS_GENRE", "Crime"));
        heatExists();
        assertThrows(IllegalArgumentException.class, () -> service.addRelation("Heat", "HAS_GENRE", "NotAGenre"));
    }

    @Test
    void addingAGenreTheMovieAlreadyHasChangesNothing() {
        heatExists();
        when(neo4j.exists(contains("g:Genre {genreName: $n}"), any(Map.class))).thenReturn(true);
        when(neo4j.exists(contains("MovieGenre)-[:GENRES]"), any(Map.class))).thenReturn(true);
        service.addRelation("Heat", "HAS_GENRE", "Crime");
        verify(neo4j, never()).querySingle(contains("MERGE (mg"), any(Map.class), any(Function.class));
    }

    @Test
    void aReviewRelationIsDeletedByRemovingTheReview() {
        service.deleteRelation("ur1", "REVIEWED", "Heat");
        verify(neo4j).querySingle(contains("DETACH DELETE j, rv"), any(Map.class), any(Function.class));
    }

    @Test
    void onlyGenreRelationsCanBeChanged() {
        assertThrows(IllegalArgumentException.class, () -> service.updateRelation(
                new MovieGraphEditorService.Relation("ur1", "REVIEWED", "Heat"),
                new MovieGraphEditorService.Relation("ur1", "REVIEWED", "Other")));
    }

    @Test
    void onlyGenresCanBeCreated() {
        assertThrows(IllegalArgumentException.class, () -> service.createEntity("X", "Movie"));
        assertThrows(IllegalArgumentException.class, () -> service.createEntity(" ", ""));
        service.createEntity("Noir", "");
        verify(neo4j).querySingle(contains("CREATE (g:Genre"), any(Map.class), any(Function.class));
    }

    @Test
    void usersCannotBeRenamed() {
        assertThrows(IllegalArgumentException.class, () -> service.renameEntity("ur1", "ur2"));
    }

    @Test
    void renamingAMovieChangesItsTitleOnly() {
        heatExists();
        service.renameEntity("Heat", "Heat (1995)");
        verify(graph).editMovie("tt1", "Heat (1995)", null, null);
    }

    @Test
    void propertiesCannotBeRemoved() {
        assertThrows(IllegalArgumentException.class, () -> service.setMetadata("Heat", null, Map.of(), List.of("duration")));
    }

    @Test
    void aMoviesRatingAndSummaryEditOneReviewAndAnUnknownKeyIsRejected() throws Exception {
        heatExists();
        when(graph.editReview(anyString(), anyString(), any(), any(), any())).thenReturn(Map.of("embedded", true));
        // the movie's own description is compared with the stored plot, which the mock does not have: no plot edit
        Map<String, Object> out = service.setMetadata("Heat", null,
                Map.of("rating ur1", "8", "summary ur1", "Fine"), List.of());
        assertEquals(true, out.get("embedded"));
        verify(graph).editReview("ur1", "tt1", 8, "Fine", null);
        assertThrows(IllegalArgumentException.class,
                () -> service.setMetadata("Heat", null, Map.of("colour", "red"), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> service.setMetadata("Heat", null, Map.of("rating ur1", "ten"), List.of()));
    }

    @Test
    void aGenreHasNothingToEdit() {
        when(neo4j.exists(contains("Genre {genreName: $n}"), any(Map.class))).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> service.setMetadata("Crime", "x", Map.of(), List.of()));
        assertTrue(service.setMetadata("Crime", null, Map.of(), List.of()).isEmpty());
    }
}
