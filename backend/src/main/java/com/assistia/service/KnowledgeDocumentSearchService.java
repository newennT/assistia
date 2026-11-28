package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.repository.KnowledgeChunkVectorRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class KnowledgeDocumentSearchService {
    private final KnowledgeChunkVectorRepository chunks;
    private final ObjectProvider<EmbeddingProvider> providerProvider;
    private final String model;
    private final int dimensions;

    public KnowledgeDocumentSearchService(
            KnowledgeChunkVectorRepository chunks,
            ObjectProvider<EmbeddingProvider> providerProvider,
            @Value("${assistia.embedding.model:gemini-embedding-2}") String model,
            @Value("${assistia.embedding.output-dimensions:1536}") int dimensions) {
        if (model == null || model.isBlank() || model.length() > 100 || dimensions != 1536) {
            throw new IllegalArgumentException("Embedding configuration is invalid.");
        }
        this.chunks = chunks;
        this.providerProvider = providerProvider;
        this.model = model;
        this.dimensions = dimensions;
    }

    public List<KnowledgeDocumentSearchResult> search(String question, Integer requestedLimit) {
        if (question == null || question.isBlank() || question.length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La question de recherche est invalide.");
        }
        int limit = requestedLimit == null ? 5 : requestedLimit;
        if (limit < 1 || limit > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "La limite de résultats doit être comprise entre 1 et 20.");
        }

        EmbeddingProvider provider = providerProvider.getIfAvailable();
        if (provider == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Le fournisseur d'embeddings n'est pas configuré.");
        }

        float[] queryVector;
        try {
            queryVector = provider.embedQuery(question.strip());
        } catch (EmbeddingProviderException exception) {
            HttpStatus status = exception.isRetryable() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status,
                    "Le fournisseur d'embeddings n'a pas pu traiter la recherche.", exception);
        }
        validateQueryVector(queryVector);
        return chunks.search(queryVector, limit, model, dimensions).stream()
                .map(KnowledgeDocumentSearchResult::from)
                .toList();
    }

    private void validateQueryVector(float[] vector) {
        if (vector == null || vector.length != dimensions) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Le fournisseur d'embeddings a retourné un vecteur invalide.");
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Le fournisseur d'embeddings a retourné un vecteur invalide.");
            }
        }
    }
}
