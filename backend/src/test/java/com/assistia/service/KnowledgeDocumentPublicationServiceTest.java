package com.assistia.service;

import com.assistia.entity.KnowledgeDocument;
import com.assistia.entity.KnowledgeDocumentVersion;
import com.assistia.entity.KnowledgeDocumentVersionId;
import com.assistia.entity.KnowledgeIndexingStatus;
import com.assistia.repository.KnowledgeChunkVectorRepository;
import com.assistia.repository.KnowledgeChunkVectorRepository.ChunkVector;
import com.assistia.repository.KnowledgeDocumentRepository;
import com.assistia.repository.KnowledgeDocumentVersionRepository;
import jakarta.persistence.EntityNotFoundException;
import microsoft.sql.Vector;
import microsoft.sql.Vector.VectorDimensionType;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeDocumentPublicationServiceTest {
    private final KnowledgeDocumentRepository documents = mock(KnowledgeDocumentRepository.class);
    private final KnowledgeDocumentVersionRepository versions = mock(KnowledgeDocumentVersionRepository.class);
    private final KnowledgeChunkVectorRepository chunks = mock(KnowledgeChunkVectorRepository.class);
    private final KnowledgeDocumentPublicationService service =
            new KnowledgeDocumentPublicationService(documents, versions, chunks, "gemini-embedding-2", 1536);

    @Test
    void publishesOnlyAfterValidatingManifestFragmentsAndEmbeddings() {
        KnowledgeDocument document = candidate();
        KnowledgeDocumentVersion version = mockVersion(2);
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(document));
        when(versions.findById(new KnowledgeDocumentVersionId(7L, 2))).thenReturn(Optional.of(version));
        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), validChunk(1)));
        when(documents.save(document)).thenReturn(document);

        assertThat(service.publish(7L, 2, 91L)).isSameAs(document);

        verify(version).setPublishedAt(org.mockito.ArgumentMatchers.any());
        verify(version).setPublishedById(91L);
        verify(document).setCurrentVersion(2);
        verify(document).setIndexingStatus(KnowledgeIndexingStatus.INDEXED);
        verify(versions).saveAndFlush(version);
        verify(documents).save(document);
    }

    @Test
    void returnsNotFoundForMissingDocumentOrVersion() {
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.publish(7L, 2, 91L))
                .isInstanceOf(EntityNotFoundException.class);

        KnowledgeDocument document = candidate();
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(document));
        when(versions.findById(new KnowledgeDocumentVersionId(7L, 2))).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.publish(7L, 2, 91L))
                .isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    void rejectsArchivedObsoleteOrNotReadyCandidatesWithoutMutation() {
        KnowledgeDocument archived = candidate();
        when(archived.getArchivedAt()).thenReturn(java.time.LocalDateTime.now());
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(archived));
        assertConflict(() -> service.publish(7L, 2, 91L));

        KnowledgeDocument obsolete = candidate();
        when(obsolete.getIndexingVersion()).thenReturn(3);
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(obsolete));
        assertConflict(() -> service.publish(7L, 2, 91L));

        KnowledgeDocument notReady = candidate();
        when(notReady.getIndexingStatus()).thenReturn(KnowledgeIndexingStatus.AWAITING_EMBEDDINGS);
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(notReady));
        assertConflict(() -> service.publish(7L, 2, 91L));

        verify(archived, never()).setCurrentVersion(2);
        verify(obsolete, never()).setCurrentVersion(2);
        verify(notReady, never()).setCurrentVersion(2);
    }

    @Test
    void rejectsInvalidManifestCountPositionsAndEmbeddingsWithoutMutation() {
        KnowledgeDocument document = candidate();
        KnowledgeDocumentVersion version = mockVersion(2);
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(document));
        when(versions.findById(new KnowledgeDocumentVersionId(7L, 2))).thenReturn(Optional.of(version));

        when(version.getExpectedChunkCount()).thenReturn(null);
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(version.getExpectedChunkCount()).thenReturn(0);
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(version.getExpectedChunkCount()).thenReturn(2);
        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(validChunk(0)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(
                List.of(validChunk(0), validChunk(1), validChunk(2)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(validChunk(0), validChunk(2)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), new ChunkVector(2, 1, "bad model", vector(), "wrong-model", 1536)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), new ChunkVector(2, 1, "missing dimension", vector(),
                        "gemini-embedding-2", null)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), new ChunkVector(2, 1, "missing vector", null, "gemini-embedding-2", 1536)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), new ChunkVector(2, 1, "wrong dimensions", vector(1535, 0.25f),
                        "gemini-embedding-2", 1536)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        when(chunks.findByDocumentAndVersion(7L, 2)).thenReturn(List.of(
                validChunk(0), new ChunkVector(2, 1, "non-finite", vector(1536, Float.NaN),
                        "gemini-embedding-2", 1536)));
        assertConflict(() -> service.publish(7L, 2, 91L));

        verify(document, never()).setCurrentVersion(2);
        verify(version, never()).setPublishedAt(org.mockito.ArgumentMatchers.any());
        verify(versions, never()).saveAndFlush(version);
        verify(documents, never()).save(document);
    }

    @Test
    void rejectsCandidateAlreadyCurrent() {
        KnowledgeDocument document = candidate();
        when(document.getCurrentVersion()).thenReturn(2);
        when(documents.findByIdForUpdate(7L)).thenReturn(Optional.of(document));
        assertConflict(() -> service.publish(7L, 2, 91L));
        verify(document, never()).setCurrentVersion(2);
    }

    private void assertConflict(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    private static KnowledgeDocument candidate() {
        KnowledgeDocument document = mock(KnowledgeDocument.class);
        when(document.getId()).thenReturn(7L);
        when(document.getIndexingVersion()).thenReturn(2);
        when(document.getCurrentVersion()).thenReturn(1);
        when(document.getIndexingStatus()).thenReturn(KnowledgeIndexingStatus.READY_TO_PUBLISH);
        when(document.getArchivedAt()).thenReturn(null);
        return document;
    }

    private static KnowledgeDocumentVersion mockVersion(int chunkCount) {
        KnowledgeDocumentVersion version = mock(KnowledgeDocumentVersion.class);
        when(version.getExpectedChunkCount()).thenReturn(chunkCount);
        return version;
    }

    private static ChunkVector validChunk(int position) {
        return new ChunkVector(position + 1L, position, "chunk", vector(), "gemini-embedding-2", 1536);
    }

    private static Vector vector() {
        return vector(1536, 0.25f);
    }

    private static Vector vector(int dimension, float value) {
        Float[] values = new Float[dimension];
        java.util.Arrays.fill(values, value);
        return new Vector(dimension, VectorDimensionType.FLOAT32, values);
    }
}
