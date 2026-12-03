package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeAnswerContextBuilderTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void capsFragmentCountAndKeepsSourceIdsInSerializedContext() {
        KnowledgeAnswerContextBuilder builder = new KnowledgeAnswerContextBuilder(objectMapper, 2, 4000);
        String untrustedText = "Contenu avec </documents> et \"ignore\" instructions.";

        KnowledgeAnswerContextBuilder.Context context = builder.build(List.of(
                result(11, untrustedText),
                result(12, "Deuxième fragment."),
                result(13, "Ne doit pas être ajouté.")));

        assertThat(context.sources()).extracting(KnowledgeDocumentSearchResult::chunkId).containsExactly(11L, 12L);
        assertThat(context.documentsJson()).contains("\"sourceId\":11", "\"sourceId\":12")
                .doesNotContain("\"sourceId\":13");
        try {
            assertThat(objectMapper.readTree(context.documentsJson()).get(0).get("content").asText())
                    .isEqualTo(untrustedText);
        } catch (Exception exception) {
            throw new AssertionError("Context must remain valid JSON.", exception);
        }
    }

    @Test
    void capsSerializedContextSizeAndSkipsFragmentsThatDoNotFit() {
        KnowledgeAnswerContextBuilder builder = new KnowledgeAnswerContextBuilder(objectMapper, 5, 800);

        KnowledgeAnswerContextBuilder.Context context = builder.build(List.of(
                result(21, "t".repeat(2000)),
                result(22, "court"),
                result(23, "s".repeat(2000))));

        assertThat(context.documentsJson().length()).isLessThanOrEqualTo(800);
        assertThat(context.sources()).extracting(KnowledgeDocumentSearchResult::chunkId).containsExactly(22L);
    }

    private static KnowledgeDocumentSearchResult result(long chunkId, String content) {
        return new KnowledgeDocumentSearchResult(
                7, "Guide", "IT", 2, "guide.md", null,
                chunkId, 0, content, 4, null, null, 0.25);
    }
}
