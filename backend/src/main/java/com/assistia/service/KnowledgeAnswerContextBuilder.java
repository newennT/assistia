package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

@Component
public class KnowledgeAnswerContextBuilder {
    private final ObjectMapper objectMapper;
    private final int maxFragments;
    private final int maxCharacters;

    public KnowledgeAnswerContextBuilder(
            ObjectMapper objectMapper,
            @Value("${assistia.rag.context.max-fragments:5}") int maxFragments,
            @Value("${assistia.rag.context.max-characters:12000}") int maxCharacters) {
        if (maxFragments < 1 || maxFragments > 20 || maxCharacters < 2) {
            throw new IllegalArgumentException("RAG context limits are invalid.");
        }
        this.objectMapper = objectMapper;
        this.maxFragments = maxFragments;
        this.maxCharacters = maxCharacters;
    }

    public Context build(List<KnowledgeDocumentSearchResult> results) {
        List<KnowledgeDocumentSearchResult> selectedSources = new ArrayList<>();
        List<ContextFragment> selectedFragments = new ArrayList<>();
        String documentsJson = "[]";
        for (KnowledgeDocumentSearchResult result : results) {
            if (selectedFragments.size() >= maxFragments) {
                break;
            }
            ContextFragment fragment = new ContextFragment(
                    result.chunkId(),
                    result.documentId(),
                    result.documentTitle(),
                    result.documentVersion(),
                    result.chunkPosition(),
                    result.sourcePage(),
                    result.content());
            selectedFragments.add(fragment);
            String candidateJson = serialize(selectedFragments);
            if (candidateJson.length() <= maxCharacters) {
                documentsJson = candidateJson;
                selectedSources.add(result);
            } else {
                selectedFragments.removeLast();
            }
        }
        return new Context(List.copyOf(selectedSources), documentsJson);
    }

    public int maxFragments() {
        return maxFragments;
    }

    private String serialize(List<ContextFragment> fragments) {
        try {
            return objectMapper.writeValueAsString(fragments);
        } catch (JsonProcessingException exception) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR, "Le contexte documentaire n'a pas pu être construit.");
        }
    }

    public record Context(List<KnowledgeDocumentSearchResult> sources, String documentsJson) {
    }

    private record ContextFragment(
            long sourceId,
            long documentId,
            String documentTitle,
            Integer documentVersion,
            int chunkPosition,
            Integer sourcePage,
            String content) {
    }
}
