package com.moviesApp.controllers;

import com.moviesApp.service.KnowledgeEditorService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

@RestController
@RequestMapping("/knowledge/editor/{label}")
public class KnowledgeEditorController {

    public record Relation(String source, String type, String target) {}

    public record RelationChange(Relation before, Relation after) {}

    public record NewEntity(String name, String type) {}

    public record Rename(String name, String newName) {}

    public record Iri(String name, String iri) {}

    public record Metadata(String name, String description, String definition, List<String> aliases,
                           Map<String, Object> set, List<String> remove) {}

    private final KnowledgeEditorService editor;

    public KnowledgeEditorController(KnowledgeEditorService editor) {
        this.editor = editor;
    }

    @GetMapping("/node")
    public ResponseEntity<?> node(@PathVariable String label, @RequestParam String name) {
        return respond(() -> editor.node(label, name));
    }

    @PostMapping("/relations")
    public ResponseEntity<?> add(@PathVariable String label, @RequestBody Relation r) {
        return respond(() -> {
            editor.addRelation(label, r.source(), r.type(), r.target());
            return Map.of("ok", true);
        });
    }

    @PutMapping("/relations")
    public ResponseEntity<?> update(@PathVariable String label, @RequestBody RelationChange c) {
        return respond(() -> {
            editor.updateRelation(label, c.before().source(), c.before().type(), c.before().target(),
                    c.after().source(), c.after().type(), c.after().target());
            return Map.of("ok", true);
        });
    }

    @DeleteMapping("/relations")
    public ResponseEntity<?> delete(@PathVariable String label, @RequestParam String source,
                                    @RequestParam String type, @RequestParam String target) {
        return respond(() -> {
            editor.deleteRelation(label, source, type, target);
            return Map.of("ok", true);
        });
    }

    @PostMapping("/entities")
    public ResponseEntity<?> createEntity(@PathVariable String label, @RequestBody NewEntity body) {
        return respond(() -> Map.of("ok", true, "embedded", editor.createEntity(label, body.name(), body.type())));
    }

    @PutMapping("/entities")
    public ResponseEntity<?> renameEntity(@PathVariable String label, @RequestBody Rename body) {
        return respond(() -> Map.of("ok", true, "embedded", editor.renameEntity(label, body.name(), body.newName())));
    }

    @PutMapping("/iri")
    public ResponseEntity<?> iri(@PathVariable String label, @RequestBody Iri body) {
        return respond(() -> {
            editor.setIri(label, body.name(), body.iri());
            return Map.of("ok", true);
        });
    }

    @PutMapping("/metadata")
    public ResponseEntity<?> metadata(@PathVariable String label, @RequestBody Metadata m) {
        return respond(() -> {
            editor.setMetadata(label, m.name(), m.description(), m.definition(), m.aliases(), m.set(), m.remove());
            return Map.of("ok", true);
        });
    }

    @GetMapping("/suggest/{kind}")
    public ResponseEntity<?> suggest(@PathVariable String label, @PathVariable String kind, @RequestParam String name) {
        return respond(() -> switch (kind) {
            case "relations" -> editor.suggestRelations(label, name);
            case "metadata" -> editor.suggestMetadata(label, name);
            case "iri" -> Map.of("suggestions", editor.suggestIris(name));
            default -> throw new IllegalArgumentException("Unknown suggestion kind");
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
