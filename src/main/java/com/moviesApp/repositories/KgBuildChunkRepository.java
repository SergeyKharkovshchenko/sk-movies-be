package com.moviesApp.repositories;

import com.moviesApp.entities.KgBuildChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface KgBuildChunkRepository extends JpaRepository<KgBuildChunk, Long> {

    Optional<KgBuildChunk> findByBuildIdAndSectionIndexAndChunkIndex(String buildId, int sectionIndex, int chunkIndex);

    List<KgBuildChunk> findByBuildIdOrderBySectionIndexAscChunkIndexAsc(String buildId);

    List<KgBuildChunk> findByBuildIdAndStatusOrderBySectionIndexAscChunkIndexAsc(String buildId, String status);

    /** Counts one try. Returns 0 when the chunk is already DONE or FAILED, so the job is a no-op. */
    @Modifying
    @Transactional
    @Query("update KgBuildChunk c set c.attempts = c.attempts + 1, c.updatedAt = :now " +
            "where c.id = :id and c.status = 'PENDING'")
    int claimAttempt(@Param("id") Long id, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuildChunk c set c.status = 'DONE', c.acceptedJson = :accepted, c.rejectedJson = :rejected, " +
            "c.errorMessage = null, c.updatedAt = :now where c.id = :id and c.status = 'PENDING'")
    int markDone(@Param("id") Long id, @Param("accepted") String accepted, @Param("rejected") String rejected,
                 @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update KgBuildChunk c set c.status = 'FAILED', c.errorMessage = :error, c.updatedAt = :now " +
            "where c.id = :id and c.status = 'PENDING'")
    int markFailed(@Param("id") Long id, @Param("error") String error, @Param("now") Instant now);

    /** Puts failed chunks back to PENDING with a fresh attempt budget. Returns how many were reset. */
    @Modifying
    @Transactional
    @Query("update KgBuildChunk c set c.status = 'PENDING', c.attempts = 0, c.errorMessage = null, c.updatedAt = :now " +
            "where c.buildId = :buildId and c.status = 'FAILED'")
    int resetFailed(@Param("buildId") String buildId, @Param("now") Instant now);
}
