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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class KnowledgeDocumentPublicationService {
    private final KnowledgeDocumentRepository documents;
    private final KnowledgeDocumentVersionRepository versions;
    private final KnowledgeChunkVectorRepository chunks;
    private final String model;
    private final int dimensions;

    public KnowledgeDocumentPublicationService(
            KnowledgeDocumentRepository documents,
            KnowledgeDocumentVersionRepository versions,
            KnowledgeChunkVectorRepository chunks,
            @Value("${assistia.embedding.model:gemini-embedding-2}") String model,
            @Value("${assistia.embedding.output-dimensions:1536}") int dimensions) {
        if (model == null || model.isBlank() || model.length() > 100 || dimensions != 1536) {
            throw new IllegalArgumentException("Embedding configuration is invalid.");
        }
        this.documents = documents;
        this.versions = versions;
        this.chunks = chunks;
        this.model = model;
        this.dimensions = dimensions;
    }

    @Transactional
    public KnowledgeDocument publish(Long documentId, Integer versionNumber, Long publishedById) {
        KnowledgeDocument document = documents.findByIdForUpdate(documentId)
                .orElseThrow(() -> new EntityNotFoundException("Document introuvable."));

        if (document.getArchivedAt() != null
                || !versionNumber.equals(document.getIndexingVersion())
                || versionNumber.equals(document.getCurrentVersion())
                || document.getIndexingStatus() != KnowledgeIndexingStatus.READY_TO_PUBLISH) {
            throw notPublishable();
        }

        KnowledgeDocumentVersion version = versions.findById(
                        new KnowledgeDocumentVersionId(documentId, versionNumber))
                .orElseThrow(() -> new EntityNotFoundException("Version documentaire introuvable."));
        Integer expectedCount = version.getExpectedChunkCount();
        if (expectedCount == null || expectedCount <= 0 || publishedById == null) {
            throw notPublishable();
        }

        List<ChunkVector> rows = chunks.findByDocumentAndVersion(documentId, versionNumber);
        if (rows.size() != expectedCount) {
            throw notPublishable();
        }
        for (int position = 0; position < expectedCount; position++) {
            ChunkVector chunk = rows.get(position);
            if (chunk.position() != position || !hasValidEmbedding(chunk)) {
                throw notPublishable();
            }
        }

        document.setCurrentVersion(versionNumber);
        document.setIndexingStatus(KnowledgeIndexingStatus.INDEXED);
        version.setPublishedAt(LocalDateTime.now());
        version.setPublishedById(publishedById);
        versions.saveAndFlush(version);
        return documents.save(document);
    }

    private boolean hasValidEmbedding(ChunkVector chunk) {
        Vector vector = chunk.vector();
        if (vector == null || !model.equals(chunk.model())
                || chunk.dimension() == null || chunk.dimension() != dimensions
                || vector.getDimensionCount() != dimensions
                || vector.getVectorDimensionType() != VectorDimensionType.FLOAT32) {
            return false;
        }
        Object[] values = vector.getData();
        if (values == null || values.length != dimensions) {
            return false;
        }
        for (Object value : values) {
            if (!(value instanceof Float number) || !Float.isFinite(number)) {
                return false;
            }
        }
        return true;
    }

    private static ResponseStatusException notPublishable() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "La version documentaire ne satisfait pas les conditions de publication.");
    }
}
