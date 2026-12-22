package com.moviesApp.repositories;

import com.moviesApp.entities.KgBuild;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface KgBuildRepository extends JpaRepository<KgBuild, String> {

    List<KgBuild> findTop20ByLabelOrderByCreatedAtDesc(String label);

    List<KgBuild> findTop20ByOrderByCreatedAtDesc();

    /** True while a build of this label is still moving (a crashed build stops updating and ages out). */
    boolean existsByLabelAndStatusInAndUpdatedAtAfter(String label, Collection<String> statuses, Instant after);

    /** All chunk rows exist; hand them to the queue. */
    @Modifying
    @Transactional
    @Query("update KgBuild b set b.status = 'EXTRACTING', b.totalChunks = :total, b.updatedAt = :now " +
            "where b.id = :id and b.status = 'PREPARING'")
    int startExtracting(@Param("id") String id, @Param("total") int total, @Param("now") Instant now);

    /** Exactly-once per chunk: the caller only calls this after a guarded chunk update returned 1. */
    @Modifying
    @Transactional
    @Query("update KgBuild b set b.doneChunks = b.doneChunks + 1, b.acceptedTriples = b.acceptedTriples + :accepted, " +
            "b.rejectedTriples = b.rejectedTriples + :rejected, b.updatedAt = :now where b.id = :id")
    int chunkDone(@Param("id") String id, @Param("accepted") int accepted, @Param("rejected") int rejected,
                  @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuild b set b.failedChunks = b.failedChunks + 1, b.updatedAt = :now where b.id = :id")
    int chunkFailed(@Param("id") String id, @Param("now") Instant now);

    /** Moves the failed chunks back into play: they stop counting as failed and the build is extracting again. */
    @Modifying
    @Transactional
    @Query("update KgBuild b set b.failedChunks = b.failedChunks - :n, b.status = 'EXTRACTING', b.finishedAt = null, " +
            "b.updatedAt = :now where b.id = :id and b.failedChunks >= :n")
    int reopenFailed(@Param("id") String id, @Param("n") int n, @Param("now") Instant now);

    /**
     * Returns 1 for exactly one caller: the one whose chunk completed the set. That caller publishes
     * the finalize message; everyone else sees 0.
     */
    @Modifying
    @Transactional
    @Query("update KgBuild b set b.status = 'FINALIZING', b.updatedAt = :now where b.id = :id " +
            "and b.status = 'EXTRACTING' and b.doneChunks + b.failedChunks >= b.totalChunks")
    int claimFinalize(@Param("id") String id, @Param("now") Instant now);

    /** For builds with no text chunks (CSV import, empty sections): skip straight to finalizing. */
    @Modifying
    @Transactional
    @Query("update KgBuild b set b.status = 'FINALIZING', b.totalChunks = 0, b.updatedAt = :now " +
            "where b.id = :id and b.status = 'PREPARING'")
    int finalizeWithoutChunks(@Param("id") String id, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuild b set b.status = :status, b.acceptedTriples = :accepted, b.rejectedTriples = :rejected, " +
            "b.summaryJson = :summary, b.errorMessage = null, b.finishedAt = :now, b.updatedAt = :now where b.id = :id")
    int finish(@Param("id") String id, @Param("status") String status, @Param("accepted") int accepted,
               @Param("rejected") int rejected, @Param("summary") String summary, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuild b set b.status = 'FAILED', b.errorMessage = :error, b.finishedAt = :now, " +
            "b.updatedAt = :now where b.id = :id")
    int fail(@Param("id") String id, @Param("error") String error, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuild b set b.updatedAt = :now where b.id = :id")
    int touch(@Param("id") String id, @Param("now") Instant now);
}
