package com.moviesApp.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviesApp.entities.KgBuild;
import com.moviesApp.entities.KgBuildChunk;
import com.moviesApp.messaging.KgBuildPublisher;
import com.moviesApp.messaging.KgChunkJob;
import com.moviesApp.rag.EntityExtractorService;
import com.moviesApp.rag.EntityExtractorService.ExtractionResult;
import com.moviesApp.rag.EntityExtractorService.Triple;
import com.moviesApp.repositories.KgBuildChunkRepository;
import com.moviesApp.repositories.KgBuildRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The chunk consumer: duplicates, retries, parking, and who publishes the finalize message. */
class KgBuildServiceTest {

    private static final Map<String, Object> VOCAB = Map.of("terms", List.of(
            Map.of("term", "Napoleon", "type", "Person", "aliases", List.of()),
            Map.of("term", "Waterloo", "type", "Event", "aliases", List.of())));
    private static final Map<String, Object> ONTOLOGY = Map.of(
            "classes", List.of(Map.of("name", "Person"), Map.of("name", "Event")),
            "relations", List.of(Map.of("name", "FOUGHT_AT", "domain", "Person", "range", "Event")));

    private static final KgChunkJob JOB = new KgChunkJob("b1", 0, 0);

    private KgBuildRepository builds;
    private KgBuildChunkRepository chunks;
    private OntologyDraftService drafts;
    private OntologyGraphWriter writer;
    private EntityExtractorService extractor;
    private KgBuildPublisher publisher;
    private KgBuildService service;

    @BeforeEach
    void setUp() {
        builds = mock(KgBuildRepository.class);
        chunks = mock(KgBuildChunkRepository.class);
        drafts = mock(OntologyDraftService.class);
        writer = mock(OntologyGraphWriter.class);
        extractor = mock(EntityExtractorService.class);
        publisher = mock(KgBuildPublisher.class);
        service = new KgBuildService(builds, chunks, drafts, mock(KnowledgeService.class), writer, extractor,
                publisher, new ObjectMapper(), new SimpleMeterRegistry());

        when(builds.findById("b1")).thenReturn(Optional.of(new KgBuild("b1", "napoleon", false)));
        when(drafts.approvedPayloads("napoleon")).thenReturn(Map.of(
                OntologyStage.VOCABULARY, VOCAB, OntologyStage.ONTOLOGY, ONTOLOGY));
    }

    /** A chunk row that has already been tried {@code triesBefore} times (claimAttempt adds one). */
    private void chunkRow(int triesBefore) {
        KgBuildChunk row = new KgBuildChunk("b1", 0, 0, "Career", "Career::chunk::0", "Napoleon fought at Waterloo.");
        ReflectionTestUtils.setField(row, "id", 7L);
        ReflectionTestUtils.setField(row, "attempts", triesBefore);
        when(chunks.findByBuildIdAndSectionIndexAndChunkIndex("b1", 0, 0)).thenReturn(Optional.of(row));
        when(chunks.claimAttempt(eq(7L), any(Instant.class))).thenReturn(1);
    }

    @Test
    void aSuccessfulChunkStoresItsTriplesAndCountsOnce() {
        chunkRow(0);
        when(extractor.extract(anyString(), anyList(), anyList())).thenReturn(new ExtractionResult(
                List.of(new Triple("Napoleon", "FOUGHT_AT", "Waterloo"), new Triple("Blücher", "FOUGHT_AT", "Waterloo")),
                Map.of(), List.of(), Map.of("Napoleon|FOUGHT_AT|Waterloo", "Napoleon fought at Waterloo.")));
        when(chunks.markDone(eq(7L), anyString(), anyString(), any(Instant.class))).thenReturn(1);

        service.processChunk(JOB);

        verify(writer).storeTriple("napoleon", "Napoleon", "FOUGHT_AT", "Waterloo",
                "Napoleon fought at Waterloo.", "Career", "Career::chunk::0");
        verify(builds).chunkDone(eq("b1"), eq(1), eq(1), any(Instant.class)); // 1 accepted, 1 rejected
        verify(publisher, never()).extractLater(any());
        verify(builds).claimFinalize(eq("b1"), any(Instant.class));
    }

    @Test
    void aMessageForAnAlreadyFinishedChunkDoesNothing() {
        chunkRow(0);
        when(chunks.claimAttempt(eq(7L), any(Instant.class))).thenReturn(0);

        service.processChunk(JOB);

        verify(extractor, never()).extract(anyString(), anyList(), anyList());
        verify(builds, never()).chunkDone(anyString(), anyInt(), anyInt(), any(Instant.class));
    }

    @Test
    void aTwiceDeliveredChunkIsCountedOnce() {
        chunkRow(0);
        when(extractor.extract(anyString(), anyList(), anyList())).thenReturn(ExtractionResult.empty());
        when(chunks.markDone(eq(7L), anyString(), anyString(), any(Instant.class))).thenReturn(0); // lost the race

        service.processChunk(JOB);

        verify(builds, never()).chunkDone(anyString(), anyInt(), anyInt(), any(Instant.class));
    }

    @Test
    void aFailureWithAttemptsLeftGoesToTheRetryQueue() {
        chunkRow(0);
        when(extractor.extract(anyString(), anyList(), anyList())).thenThrow(new RuntimeException("429 Too Many Requests"));

        service.processChunk(JOB);

        verify(publisher).extractLater(JOB);
        verify(publisher, never()).park(any());
        verify(chunks, never()).markFailed(anyLong(), anyString(), any(Instant.class));
        verify(builds, never()).chunkFailed(anyString(), any(Instant.class));
    }

    @Test
    void theLastFailedAttemptMarksTheChunkFailedAndParksTheJob() {
        chunkRow(KgBuildService.MAX_ATTEMPTS - 1);
        when(extractor.extract(anyString(), anyList(), anyList())).thenThrow(new RuntimeException("boom"));
        when(chunks.markFailed(eq(7L), eq("boom"), any(Instant.class))).thenReturn(1);

        service.processChunk(JOB);

        verify(builds).chunkFailed(eq("b1"), any(Instant.class));
        verify(publisher).park(JOB);
        verify(publisher, never()).extractLater(any());
        verify(builds).claimFinalize(eq("b1"), any(Instant.class)); // a failed chunk can complete the set
    }

    @Test
    void theConsumerThatCompletesTheSetPublishesFinalizeOnce() {
        chunkRow(0);
        when(extractor.extract(anyString(), anyList(), anyList())).thenReturn(ExtractionResult.empty());
        when(chunks.markDone(eq(7L), anyString(), anyString(), any(Instant.class))).thenReturn(1);
        when(builds.claimFinalize(eq("b1"), any(Instant.class))).thenReturn(1);

        service.processChunk(JOB);

        verify(publisher).finalizeBuild("b1");
    }

    @Test
    void aConsumerThatDoesNotCompleteTheSetPublishesNothing() {
        chunkRow(0);
        when(extractor.extract(anyString(), anyList(), anyList())).thenReturn(ExtractionResult.empty());
        when(chunks.markDone(eq(7L), anyString(), anyString(), any(Instant.class))).thenReturn(1);
        when(builds.claimFinalize(eq("b1"), any(Instant.class))).thenReturn(0);

        service.processChunk(JOB);

        verify(publisher, never()).finalizeBuild(anyString());
    }

    @Test
    void everyChunkIsListedAsItsOwnMessageWithItsOwnStatus() {
        KgBuildChunk done = new KgBuildChunk("b1", 0, 0, "Career", "Career::chunk::0", "text");
        ReflectionTestUtils.setField(done, "status", KgBuildChunk.DONE);
        ReflectionTestUtils.setField(done, "attempts", 1);
        ReflectionTestUtils.setField(done, "acceptedJson", "[[\"Napoleon\",\"FOUGHT_AT\",\"Waterloo\"]]");
        ReflectionTestUtils.setField(done, "rejectedJson", "[{\"subject\":\"Blücher\"},{\"subject\":\"Wellington\"}]");
        KgBuildChunk retrying = new KgBuildChunk("b1", 0, 1, "Career", "Career::chunk::1", "text");
        ReflectionTestUtils.setField(retrying, "attempts", 2);
        KgBuildChunk failed = new KgBuildChunk("b1", 1, 0, "Exile", "Exile::chunk::0", "text");
        ReflectionTestUtils.setField(failed, "status", KgBuildChunk.FAILED);
        ReflectionTestUtils.setField(failed, "attempts", 3);
        ReflectionTestUtils.setField(failed, "errorMessage", "429 Too Many Requests");
        when(builds.existsById("b1")).thenReturn(true);
        when(chunks.findByBuildIdOrderBySectionIndexAscChunkIndexAsc("b1")).thenReturn(List.of(done, retrying, failed));

        List<Map<String, Object>> messages = service.chunkMessages("b1");

        org.junit.jupiter.api.Assertions.assertEquals(3, messages.size());
        org.junit.jupiter.api.Assertions.assertEquals("DONE", messages.get(0).get("status"));
        org.junit.jupiter.api.Assertions.assertEquals(1, messages.get(0).get("accepted"));
        org.junit.jupiter.api.Assertions.assertEquals(2, messages.get(0).get("rejected"));
        org.junit.jupiter.api.Assertions.assertEquals("PENDING", messages.get(1).get("status"));
        org.junit.jupiter.api.Assertions.assertEquals(2, messages.get(1).get("attempts"));
        org.junit.jupiter.api.Assertions.assertEquals(2, messages.get(1).get("chunk"));
        org.junit.jupiter.api.Assertions.assertEquals("FAILED", messages.get(2).get("status"));
        org.junit.jupiter.api.Assertions.assertEquals(2, messages.get(2).get("sectionIndex"));
        org.junit.jupiter.api.Assertions.assertEquals("429 Too Many Requests", messages.get(2).get("error"));
        org.junit.jupiter.api.Assertions.assertEquals(KgBuildService.MAX_ATTEMPTS, messages.get(2).get("maxAttempts"));
    }
}
