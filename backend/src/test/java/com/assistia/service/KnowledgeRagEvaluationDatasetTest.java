package com.assistia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeRagEvaluationDatasetTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void loadsVersionedThirtyQuestionSetAgainstExistingSearchDocuments() throws Exception {
        KnowledgeRagEvaluationDataset dataset = KnowledgeRagEvaluationDataset.load(objectMapper);
        KnowledgeRagEvaluationDataset.DocumentFixture fixture = loadDocumentFixture();

        dataset.validate(fixture);

        assertThat(dataset.questions()).hasSize(30);
        assertThat(dataset.questions()).filteredOn(
                question -> question.category() == KnowledgeRagEvaluationDataset.QuestionCategory.ANSWERABLE)
                .hasSize(15);
        assertThat(dataset.questions()).filteredOn(
                question -> question.category() == KnowledgeRagEvaluationDataset.QuestionCategory.PARTIALLY_ANSWERABLE)
                .hasSize(5);
        assertThat(dataset.questions()).filteredOn(
                question -> question.category() == KnowledgeRagEvaluationDataset.QuestionCategory.UNANSWERABLE)
                .hasSize(10);
    }

    @Test
    void rejectsExpectedBehaviorThatDoesNotMatchTheQuestionCategory() throws Exception {
        KnowledgeRagEvaluationDataset valid = KnowledgeRagEvaluationDataset.load(objectMapper);
        KnowledgeRagEvaluationDataset.Question first = valid.questions().getFirst();
        KnowledgeRagEvaluationDataset.Question invalid = new KnowledgeRagEvaluationDataset.Question(
                first.id(), first.category(), first.question(),
                KnowledgeRagEvaluationDataset.ExpectedBehavior.ABSTAIN,
                first.relevantDocumentIds(), first.requiredFacts(), first.forbiddenClaims(),
                first.expectedSourceIds(), first.evaluationNotes());
        var questions = new java.util.ArrayList<>(valid.questions());
        questions.set(0, invalid);

        assertThatThrownBy(() -> new KnowledgeRagEvaluationDataset(
                valid.version(), valid.documentFixture(), valid.documentFixtureVersion(), questions)
                        .validate(loadDocumentFixture()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private KnowledgeRagEvaluationDataset.DocumentFixture loadDocumentFixture() throws Exception {
        try (var input = getClass().getResourceAsStream("/knowledge-search-relevance-v1.json")) {
            return objectMapper.readValue(input, KnowledgeRagEvaluationDataset.DocumentFixture.class);
        }
    }
}
