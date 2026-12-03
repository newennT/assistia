package com.assistia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Models;
import com.google.genai.types.Candidate;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GeminiKnowledgeRagGenerationProviderTest {
    private final Models models = mock(Models.class);
    private final GeminiKnowledgeRagGenerationProvider provider =
            new GeminiKnowledgeRagGenerationProvider(models, new ObjectMapper(), "test-model");

    @Test
    void returnsStructuredModelText() {
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(response("""
                        {"answer":"Vérifiez le VPN.","isSufficient":true,"limitations":[],"sourceIds":[61]}
                        """));

        assertThat(provider.generate("Pourquoi le VPN échoue ?", "[{\"sourceId\":61}]"))
                .contains("\"sourceIds\":[61]");
    }

    @Test
    void rejectsBlankModelText() {
        when(models.generateContent(anyString(), anyList(), any())).thenReturn(response(" "));

        assertThatThrownBy(() -> provider.generate("question", "[]"))
                .isInstanceOf(InvalidGeminiResponseException.class);
    }

    private static GenerateContentResponse response(String text) {
        return GenerateContentResponse.builder()
                .candidates(Candidate.builder().content(Content.fromParts(Part.fromText(text))).build())
                .build();
    }
}
