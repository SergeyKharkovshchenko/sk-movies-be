package com.moviesApp.controllers;

import com.moviesApp.service.KgBuildService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/** Monitor and recovery for knowledge-base builds (the kg_build table behind the Build stage). */
@RestController
@RequestMapping("/knowledge/builds")
public class KgBuildController {

    private final KgBuildService builds;

    public KgBuildController(KgBuildService builds) {
        this.builds = builds;
    }

    /** Latest builds, newest first; optionally only one knowledge base. */
    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String label) {
        return builds.list(label);
    }

    /** Status, chunk counters and the failed chunks with their last error. */
    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String id) {
        try {
            return ResponseEntity.ok(builds.describe(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Every chunk of the build, one per queue message, each with its own status, tries and last error. */
    @GetMapping("/{id}/chunks")
    public ResponseEntity<List<Map<String, Object>>> chunks(@PathVariable String id) {
        try {
            return ResponseEntity.ok(builds.chunkMessages(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Re-attach to a running build (for example after a page reload). Same events as POST .../populate. */
    @GetMapping(value = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String id) {
        SseEmitter emitter = new SseEmitter(900_000L);
        builds.attach(id, emitter);
        return emitter;
    }

    /** Publishes stuck work again (pending chunks, or the finalize message). Safe to call twice. */
    @PostMapping("/{id}/resume")
    public ResponseEntity<Map<String, Object>> resume(@PathVariable String id) {
        try {
            return ResponseEntity.ok(builds.resume(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Gives chunks that used up their attempts a fresh budget. */
    @PostMapping("/{id}/retry-failed")
    public ResponseEntity<Map<String, Object>> retryFailed(@PathVariable String id) {
        try {
            return ResponseEntity.ok(builds.retryFailed(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
