package com.moviesApp.controllers;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.moviesApp.service.MovieGraphKnowledgeService;

/** Read and edit the live movie graph as the "movies" knowledge base (the literal paths win over {label}). */
@RestController
public class MovieGraphKnowledgeController {

    public record MovieEdit(String movieId, String movieTitle, String duration, String plotSummary) {}

    public record ReviewEdit(String userId, String movieId, Integer rating, String reviewSummary, String reviewText) {}

    public record GenreRename(String name, String newName) {}

    private final MovieGraphKnowledgeService movies;

    public MovieGraphKnowledgeController(MovieGraphKnowledgeService movies) {
        this.movies = movies;
    }

    @GetMapping("/knowledge/graph/" + MovieGraphKnowledgeService.LABEL)
    public ResponseEntity<?> graph() {
        return respond(movies::graph);
    }

    @GetMapping("/knowledge/graph/" + MovieGraphKnowledgeService.LABEL + "/node")
    public ResponseEntity<?> node(@RequestParam String name) {
        return respond(() -> {
            Map<String, Object> details = movies.node(name);
            if (details == null) throw new NoSuchElementException("node not found");
            return details;
        });
    }

    @GetMapping("/knowledge/movies/reviews")
    public ResponseEntity<?> reviews(@RequestParam String name) {
        return respond(() -> movies.reviews(name));
    }

    @PutMapping("/knowledge/movies/movie")
    public ResponseEntity<?> movie(@RequestBody MovieEdit e) {
        return respond(() -> {
            movies.editMovie(e.movieId(), e.movieTitle(), e.duration(), e.plotSummary());
            return Map.of("ok", true);
        });
    }

    @PutMapping("/knowledge/movies/genre")
    public ResponseEntity<?> genre(@RequestBody GenreRename e) {
        return respond(() -> {
            movies.renameGenre(e.name(), e.newName());
            return Map.of("ok", true);
        });
    }

    @PutMapping("/knowledge/movies/review")
    public ResponseEntity<?> review(@RequestBody ReviewEdit e) {
        return respond(() -> {
            Map<String, Object> out = new java.util.LinkedHashMap<>(
                    movies.editReview(e.userId(), e.movieId(), e.rating(), e.reviewSummary(), e.reviewText()));
            out.put("ok", true);
            return out;
        });
    }

    private static ResponseEntity<?> respond(Callable<Object> action) {
        try {
            return ResponseEntity.ok(action.call());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }
}
