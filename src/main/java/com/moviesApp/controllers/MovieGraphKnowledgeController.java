package com.moviesApp.controllers;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.moviesApp.service.MovieGraphKnowledgeService;

/** The live movie graph as the "movies" knowledge base (the literal paths win over {label}); edits go through the knowledge editor. */
@RestController
public class MovieGraphKnowledgeController {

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
