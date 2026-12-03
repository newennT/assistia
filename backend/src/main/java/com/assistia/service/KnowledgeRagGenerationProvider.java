package com.assistia.service;

public interface KnowledgeRagGenerationProvider {
    String generate(String question, String documentsJson);
}
