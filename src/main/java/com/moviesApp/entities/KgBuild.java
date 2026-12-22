package com.moviesApp.entities;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One run of the Build stage for a knowledge base: the monitor row for the chunk queue.
 * Counters are only changed through atomic UPDATE queries (see KgBuildRepository), never by
 * saving a loaded entity, because several consumers finish chunks at the same time.
 *
 * Status: PREPARING -> EXTRACTING -> FINALIZING -> DONE | DONE_WITH_ERRORS, or FAILED.
 */
@Entity
@Table(name = "kg_build", indexes = {
        @Index(name = "idx_kg_build_label", columnList = "label,created_at")
})
public class KgBuild {

    public static final String PREPARING = "PREPARING";
    public static final String EXTRACTING = "EXTRACTING";
    public static final String FINALIZING = "FINALIZING";
    public static final String DONE = "DONE";
    public static final String DONE_WITH_ERRORS = "DONE_WITH_ERRORS";
    public static final String FAILED = "FAILED";

    @Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "label", nullable = false, length = 200)
    private String label;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "replace_mode", nullable = false)
    private boolean replaceMode;

    /** "csv" (deterministic import, no LLM chunks) or "text"; null for builds from before this column. */
    @Column(name = "source_kind", length = 10)
    private String sourceKind;

    @Column(name = "total_chunks", nullable = false)
    private int totalChunks;

    @Column(name = "done_chunks", nullable = false)
    private int doneChunks;

    @Column(name = "failed_chunks", nullable = false)
    private int failedChunks;

    @Column(name = "accepted_triples", nullable = false)
    private int acceptedTriples;

    @Column(name = "rejected_triples", nullable = false)
    private int rejectedTriples;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /** Final result (per-section counts, reconcile counts, rejected list) as JSON. */
    @Column(name = "summary_json", columnDefinition = "TEXT")
    private String summaryJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    public KgBuild() {}

    public KgBuild(String id, String label, boolean replaceMode) {
        this(id, label, replaceMode, null);
    }

    public KgBuild(String id, String label, boolean replaceMode, String sourceKind) {
        this.id = id;
        this.label = label;
        this.replaceMode = replaceMode;
        this.sourceKind = sourceKind;
        this.status = PREPARING;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public boolean isTerminal() {
        return DONE.equals(status) || DONE_WITH_ERRORS.equals(status) || FAILED.equals(status);
    }

    public String getId() { return id; }
    public String getLabel() { return label; }
    public String getStatus() { return status; }
    public boolean isReplaceMode() { return replaceMode; }
    public String getSourceKind() { return sourceKind; }
    public int getTotalChunks() { return totalChunks; }
    public int getDoneChunks() { return doneChunks; }
    public int getFailedChunks() { return failedChunks; }
    public int getAcceptedTriples() { return acceptedTriples; }
    public int getRejectedTriples() { return rejectedTriples; }
    public String getErrorMessage() { return errorMessage; }
    public String getSummaryJson() { return summaryJson; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
