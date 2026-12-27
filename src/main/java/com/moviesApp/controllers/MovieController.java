package com.moviesApp.controllers;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.moviesApp.entities.Movie;
import com.moviesApp.service.MovieService;

@RestController
public class MovieController {

    @Autowired
    private MovieService movieService;

    @GetMapping("/getAllMovies")
    public ResponseEntity<Iterable<Movie>> getAllMovies(
            @RequestParam(defaultValue = "" + MovieService.DEFAULT_LIMIT) int limit,
            @RequestParam(required = false) String genre) {
        Iterable<Movie> movies = movieService.getAllMovies(limit, genre);
        return ResponseEntity.ok(movies);
    }

    @GetMapping("/movies/genres")
    public ResponseEntity<Iterable<Map<String, Object>>> genres() {
        return ResponseEntity.ok(movieService.getGenres());
    }

    @GetMapping("/movies/recommended")
    public ResponseEntity<Iterable<Map<String, Object>>> recommendedMovies(@RequestParam List<String> movieIds) {
        return ResponseEntity.ok(movieService.recommendByGenre(movieIds));
    }

    /** Repairs movie durations that hold plot text instead of a runtime, using OMDb. Safe to repeat. */
    @PostMapping("/movies/durations/refresh")
    public ResponseEntity<Map<String, Object>> refreshDurations() {
        return ResponseEntity.ok(movieService.refreshDurations());
    }

    @GetMapping("/movies/search")
    public ResponseEntity<Iterable<Map<String, Object>>> searchMovies(@RequestParam String title) {
        return ResponseEntity.ok(movieService.searchByTitle(title));
    }

}
