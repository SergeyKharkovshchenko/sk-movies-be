package com.moviesApp.controllers;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.moviesApp.service.TestUserService;

/** Endpoints of the made-up test user (see {@link TestUserService}). */
@RestController
@RequestMapping("/test-user")
public class TestUserController {

    /** The ratings and reviews the test user is created with. */
    public record NewTestUser(List<Map<String, Object>> reviews) {
    }

    private final TestUserService testUser;

    public TestUserController(TestUserService testUser) {
        this.testUser = testUser;
    }

    @GetMapping
    public ResponseEntity<?> status() {
        return respond(testUser::status);
    }

    @GetMapping("/movies")
    public ResponseEntity<?> movies() {
        return respond(testUser::topMovies);
    }

    @GetMapping("/top-users")
    public ResponseEntity<?> topUsers(@RequestParam List<String> movieIds,
            @RequestParam(defaultValue = "10") int limit) {
        return respond(() -> testUser.topUsers(movieIds, limit));
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody NewTestUser body) {
        return respond(() -> testUser.create(body == null ? null : body.reviews()));
    }

    @DeleteMapping
    public ResponseEntity<?> delete() {
        return respond(testUser::delete);
    }

    private static ResponseEntity<?> respond(java.util.function.Supplier<Object> action) {
        try {
            return ResponseEntity.ok(action.get());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (NoSuchElementException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }
}
