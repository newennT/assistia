package com.assistia.dto.knowledge;

import com.assistia.repository.KnowledgeChunkVectorRepository.KnowledgeChunkSearchResult;

public record KnowledgeDocumentSearchResult(
        long documentId,
        String documentTitle,
        String category,
        Integer documentVersion,
        String originalFilename,
        String sourceReference,
        long chunkId,
        int chunkPosition,
        String content,
        Integer sourcePage,
        Long sourceStartOffset,
        Long sourceEndOffset,
        double cosineDistance) {

    public static KnowledgeDocumentSearchResult from(KnowledgeChunkSearchResult result) {
        return new KnowledgeDocumentSearchResult(
                result.documentId(),
                result.documentTitle(),
                result.documentCategory(),
                result.documentVersion(),
                result.originalFilename(),
                result.sourceReference(),
                result.chunkId(),
                result.chunkPosition(),
                result.content(),
                result.sourcePage(),
                result.sourceStartOffset(),
                result.sourceEndOffset(),
                result.cosineDistance());
    }
}
