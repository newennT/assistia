package com.assistia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@EnabledIfEnvironmentVariable(named = "ASSISTIA_RAG_HUMAN_REVIEW", matches = "true")
class KnowledgeRagHumanReviewTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aggregatesHumanAnnotationsForAnExistingSyntheticRun() throws IOException {
        Path runPath = requiredPath("ASSISTIA_RAG_EVALUATION_REPORT");
        Path annotationsPath = requiredPath("ASSISTIA_RAG_EVALUATION_ANNOTATIONS");
        KnowledgeRagEvaluationReport run = objectMapper.readValue(runPath.toFile(), KnowledgeRagEvaluationReport.class);
        KnowledgeRagHumanReviewInput input =
                objectMapper.readValue(annotationsPath.toFile(), KnowledgeRagHumanReviewInput.class);
        if (input.version() != 1 || input.assessments() == null || !run.runId().equals(input.runId())) {
            throw new IllegalArgumentException("Human annotations must identify the matching evaluation run.");
        }

        var overall = KnowledgeRagEvaluationMetrics.aggregateHuman(run.questions(), input.assessments());
        Map<String, KnowledgeRagEvaluationMetrics.HumanAggregate> byCategory = new LinkedHashMap<>();
        for (KnowledgeRagEvaluationDataset.QuestionCategory category
                : KnowledgeRagEvaluationDataset.QuestionCategory.values()) {
            List<KnowledgeRagEvaluationMetrics.QuestionResult> categoryResults = run.questions().stream()
                    .filter(result -> result.category() == category)
                    .toList();
            List<KnowledgeRagEvaluationMetrics.HumanAssessment> categoryAssessments = input.assessments().stream()
                    .filter(assessment -> categoryResults.stream()
                            .anyMatch(result -> result.questionId().equals(assessment.questionId())))
                    .toList();
            byCategory.put(category.name(), KnowledgeRagEvaluationMetrics.aggregateHuman(
                    categoryResults, categoryAssessments));
        }

        KnowledgeRagHumanReviewReport review = new KnowledgeRagHumanReviewReport(
                run.runId(),
                runPath.toString(),
                annotationsPath.toString(),
                Instant.now().toString(),
                run.referenceSetVersion(),
                overall,
                Map.copyOf(byCategory),
                input.assessments());
        Path outputPath = optionalOutputPath(run.runId());
        if (outputPath.toAbsolutePath().normalize().equals(runPath.toAbsolutePath().normalize())
                || outputPath.toAbsolutePath().normalize().equals(annotationsPath.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("The human review report must not overwrite its input files.");
        }
        Files.createDirectories(outputPath.toAbsolutePath().getParent());
        Files.writeString(
                outputPath,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(review),
                StandardCharsets.UTF_8);
        System.out.printf("RAG human review run=%s reviewed=%d report=%s%n",
                review.sourceRunId(), review.overall().reviewedQuestionCount(), outputPath.toAbsolutePath());
    }

    private static Path requiredPath(String environmentVariable) {
        String path = System.getenv(environmentVariable);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException(environmentVariable + " must point to a file.");
        }
        return Path.of(path);
    }

    private static Path optionalOutputPath(String runId) {
        String path = System.getenv("ASSISTIA_RAG_EVALUATION_REVIEW_REPORT");
        return path == null || path.isBlank()
                ? Path.of("target", "rag-evaluation", "human-review-" + runId + ".json")
                : Path.of(path);
    }
}
