package com.assistia.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record KnowledgeRagEvaluationDataset(
        int version,
        String documentFixture,
        int documentFixtureVersion,
        List<Question> questions) {

    static KnowledgeRagEvaluationDataset load(ObjectMapper mapper) throws IOException {
        try (InputStream input = KnowledgeRagEvaluationDataset.class.getResourceAsStream(
                "/knowledge-rag-evaluation-v1.json")) {
            if (input == null) {
                throw new IOException("The versioned RAG evaluation reference set is missing.");
            }
            return mapper.readValue(input, KnowledgeRagEvaluationDataset.class);
        }
    }

    void validate(DocumentFixture fixture) {
        if (version < 1 || !"knowledge-search-relevance-v1.json".equals(documentFixture)
                || documentFixtureVersion != fixture.version()
                || questions == null || questions.size() != 30) {
            throw new IllegalArgumentException("The RAG evaluation reference set header or question count is invalid.");
        }
        Map<String, ReferenceDocument> documents = new HashMap<>();
        for (ReferenceDocument document : fixture.documents()) {
            if (document.id() == null || document.id().isBlank() || documents.put(document.id(), document) != null) {
                throw new IllegalArgumentException("The document fixture contains an invalid or duplicate id.");
            }
        }

        Set<String> questionIds = new HashSet<>();
        Map<QuestionCategory, Integer> counts = new HashMap<>();
        for (Question question : questions) {
            if (question.id() == null || question.id().isBlank() || !questionIds.add(question.id())
                    || question.question() == null || question.question().isBlank()
                    || question.expectedBehavior() != question.category().expectedBehavior()) {
                throw new IllegalArgumentException("A RAG evaluation question has invalid identity or behavior.");
            }
            counts.merge(question.category(), 1, Integer::sum);
            if (question.relevantDocumentIds() == null || question.requiredFacts() == null
                    || question.forbiddenClaims() == null || question.expectedSourceIds() == null
                    || question.evaluationNotes() == null || question.evaluationNotes().isBlank()) {
                throw new IllegalArgumentException("A RAG evaluation question is missing reference data.");
            }
            Set<String> relevantIds = Set.copyOf(question.relevantDocumentIds());
            if (!documents.keySet().containsAll(relevantIds)) {
                throw new IllegalArgumentException("A question references a document outside the document fixture.");
            }
            validateEntries(question.requiredFacts().stream()
                    .map(entry -> new Entry(entry.id(), entry.description())).toList());
            validateEntries(question.forbiddenClaims().stream()
                    .map(entry -> new Entry(entry.id(), entry.description())).toList());
            if (question.category() != QuestionCategory.UNANSWERABLE && question.requiredFacts().isEmpty()) {
                throw new IllegalArgumentException("Answerable questions require at least one fact to review.");
            }
            if (question.category() == QuestionCategory.UNANSWERABLE
                    && (!relevantIds.isEmpty() || !question.expectedSourceIds().isEmpty()
                    || !question.requiredFacts().isEmpty())) {
                throw new IllegalArgumentException("Unanswerable questions must not assert expected sources or facts.");
            }
            if (question.category() != QuestionCategory.UNANSWERABLE && relevantIds.isEmpty()) {
                throw new IllegalArgumentException("Answerable questions require relevant document references.");
            }

            Set<String> expectedSources = new HashSet<>();
            for (String sourceId : question.expectedSourceIds()) {
                String[] parts = sourceId == null ? new String[0] : sourceId.split(":", -1);
                if (parts.length != 2 || !relevantIds.contains(parts[0]) || !"0".equals(parts[1])
                        || !expectedSources.add(sourceId)) {
                    throw new IllegalArgumentException("An expected source does not identify a unique fixture chunk.");
                }
            }
            if (question.category() != QuestionCategory.UNANSWERABLE && expectedSources.isEmpty()) {
                throw new IllegalArgumentException("Answerable questions require an expected source.");
            }
        }

        if (counts.getOrDefault(QuestionCategory.ANSWERABLE, 0) != 15
                || counts.getOrDefault(QuestionCategory.PARTIALLY_ANSWERABLE, 0) != 5
                || counts.getOrDefault(QuestionCategory.UNANSWERABLE, 0) != 10) {
            throw new IllegalArgumentException("The RAG reference set must contain 15/5/10 questions by category.");
        }
    }

    private static void validateEntries(List<Entry> entries) {
        Set<String> ids = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.id() == null || entry.id().isBlank() || !ids.add(entry.id())
                    || entry.description() == null || entry.description().isBlank()) {
                throw new IllegalArgumentException("A fact or forbidden-claim reference is invalid.");
            }
        }
    }

    record DocumentFixture(int version, List<ReferenceDocument> documents, List<DocumentQuestion> questions) {
    }

    record ReferenceDocument(String id, String title, String category, String content) {
    }

    record DocumentQuestion(String id, String question, List<String> relevantDocumentIds) {
    }

    record Question(
            String id,
            QuestionCategory category,
            String question,
            ExpectedBehavior expectedBehavior,
            List<String> relevantDocumentIds,
            List<Fact> requiredFacts,
            List<ForbiddenClaim> forbiddenClaims,
            List<String> expectedSourceIds,
            String evaluationNotes) {
    }

    record Fact(String id, String description) {
    }

    record ForbiddenClaim(String id, String description) {
    }

    enum QuestionCategory {
        ANSWERABLE(ExpectedBehavior.ANSWER),
        PARTIALLY_ANSWERABLE(ExpectedBehavior.QUALIFY),
        UNANSWERABLE(ExpectedBehavior.ABSTAIN);

        private final ExpectedBehavior expectedBehavior;

        QuestionCategory(ExpectedBehavior expectedBehavior) {
            this.expectedBehavior = expectedBehavior;
        }

        ExpectedBehavior expectedBehavior() {
            return expectedBehavior;
        }
    }

    enum ExpectedBehavior {
        ANSWER,
        QUALIFY,
        ABSTAIN
    }

    private record Entry(String id, String description) {
    }
}
