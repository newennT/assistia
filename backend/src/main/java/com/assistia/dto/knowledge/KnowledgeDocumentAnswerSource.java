package com.assistia.dto.knowledge;

public record KnowledgeDocumentAnswerSource(
        long documentId,
        String documentTitle,
        int documentVersion,
        long chunkId,
        int chunkPosition,
        Integer sourcePage,
        double cosineDistance) {
}
