package com.moviesApp.entities;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One chunk of a build: the unit of work on the extract queue. The row holds the chunk text and,
 * once processed, what extraction produced, so the message itself only needs (build, section, chunk).
 * Status: PENDING -> DONE | FAILED. Moving out of PENDING is a guarded UPDATE, so a redelivered
 * message cannot count a chunk twice.
 */
@Entity
@Table(name = "kg_build_chunk",
        uniqueConstraints = @UniqueConstraint(columnNames = {"build_id", "section_index", "chunk_index"}),
        indexes = @Index(name = "idx_kg_build_chunk_build", columnList = "build_id,status"))
public class KgBuildChunk {

    public static final String PENDING = "PENDING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "build_id", nullable = false, length = 36)
    private String buildId;

    @Column(name = "section_index", nullable = false)
    private int sectionIndex;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(name = "section_title", nullable = false, length = 500)
    private String sectionTitle;

    /** Name of the Chunk node in Neo4j (also the embedding key). */
    @Column(name = "chunk_id", nullable = false, length = 600)
    private String chunkId;

    @Column(name = "chunk_text", nullable = false, columnDefinition = "TEXT")
    private String chunkText;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    /** Accepted triples as a JSON array of [subject, predicate, object]. */
    @Column(name = "accepted_json", columnDefinition = "TEXT")
    private String acceptedJson;

    /** Rejected triples (with evidence and reason) as a JSON array of objects. */
    @Column(name = "rejected_json", columnDefinition = "TEXT")
    private String rejectedJson;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public KgBuildChunk() {}

    public KgBuildChunk(String buildId, int sectionIndex, int chunkIndex, String sectionTitle,
                        String chunkId, String chunkText) {
        this.buildId = buildId;
        this.sectionIndex = sectionIndex;
        this.chunkIndex = chunkIndex;
        this.sectionTitle = sectionTitle;
        this.chunkId = chunkId;
        this.chunkText = chunkText;
        this.status = PENDING;
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getBuildId() { return buildId; }
    public int getSectionIndex() { return sectionIndex; }
    public int getChunkIndex() { return chunkIndex; }
    public String getSectionTitle() { return sectionTitle; }
    public String getChunkId() { return chunkId; }
    public String getChunkText() { return chunkText; }
    public String getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public String getAcceptedJson() { return acceptedJson; }
    public String getRejectedJson() { return rejectedJson; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getUpdatedAt() { return updatedAt; }
}
