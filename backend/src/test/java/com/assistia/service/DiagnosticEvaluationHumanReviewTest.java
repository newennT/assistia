package com.assistia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@EnabledIfEnvironmentVariable(named = "ASSISTIA_DIAGNOSTIC_HUMAN_REVIEW", matches = "true")
class DiagnosticEvaluationHumanReviewTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aggregatesHumanAnnotationsForAVersionedDiagnosticRun() throws IOException {
        Path runPath = requiredPath("ASSISTIA_DIAGNOSTIC_EVALUATION_REPORT");
        Path annotationsPath = requiredPath("ASSISTIA_DIAGNOSTIC_EVALUATION_ANNOTATIONS");
        DiagnosticEvaluationReport run =
                objectMapper.readValue(runPath.toFile(), DiagnosticEvaluationReport.class);
        DiagnosticEvaluationHumanReviewInput input =
                objectMapper.readValue(annotationsPath.toFile(), DiagnosticEvaluationHumanReviewInput.class);
        DiagnosticEvaluationDataset dataset = DiagnosticEvaluationDataset.load(objectMapper);
        dataset.validate(loadDocumentFixture(dataset.documentFixture()));
        if (input.version() != 1
                || input.assessments() == null
                || !run.runId().equals(input.runId())
                || run.referenceSetVersion() != input.referenceSetVersion()
                || dataset.version() != run.referenceSetVersion()) {
            throw new IllegalArgumentException("Human annotations must identify the matching evaluation run.");
        }

        var overall = DiagnosticEvaluationHumanReview.aggregate(
                run.scenarios(), dataset.scenarios(), input.assessments());
        Map<String, DiagnosticEvaluationHumanReview.Aggregate> byDomain = new LinkedHashMap<>();
        for (DiagnosticEvaluationDataset.Domain domain : DiagnosticEvaluationDataset.Domain.values()) {
            List<DiagnosticEvaluationMetrics.ScenarioResult> runScenarios = run.scenarios().stream()
                    .filter(result -> result.domain() == domain)
                    .toList();
            List<DiagnosticEvaluationDataset.Scenario> referenceScenarios = dataset.scenarios().stream()
                    .filter(scenario -> scenario.domain() == domain)
                    .toList();
            byDomain.put(domain.name(), aggregateSubset(runScenarios, referenceScenarios, input.assessments()));
        }
        Map<String, DiagnosticEvaluationHumanReview.Aggregate> byDifficulty = new LinkedHashMap<>();
        for (DiagnosticEvaluationDataset.Difficulty difficulty : DiagnosticEvaluationDataset.Difficulty.values()) {
            List<DiagnosticEvaluationMetrics.ScenarioResult> runScenarios = run.scenarios().stream()
                    .filter(result -> result.difficulty() == difficulty)
                    .toList();
            List<DiagnosticEvaluationDataset.Scenario> referenceScenarios = dataset.scenarios().stream()
                    .filter(scenario -> scenario.difficulty() == difficulty)
                    .toList();
            byDifficulty.put(
                    difficulty.name(), aggregateSubset(runScenarios, referenceScenarios, input.assessments()));
        }

        DiagnosticEvaluationHumanReviewReport review = new DiagnosticEvaluationHumanReviewReport(
                run.runId(),
                runPath.toString(),
                annotationsPath.toString(),
                Instant.now().toString(),
                run.referenceSetVersion(),
                overall,
                Map.copyOf(byDomain),
                Map.copyOf(byDifficulty),
                input.assessments());
        Path outputPath = optionalOutputPath(run.runId());
        if (outputPath.toAbsolutePath().normalize().equals(runPath.toAbsolutePath().normalize())
                || outputPath.toAbsolutePath().normalize().equals(annotationsPath.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("The human review report must not overwrite an input file.");
        }
        Path parent = outputPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                outputPath,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(review),
                StandardCharsets.UTF_8);
        System.out.printf(
                "Diagnostic human review run=%s reviewed=%d report=%s%n",
                review.sourceRunId(),
                review.overall().reviewedScenarioCount(),
                outputPath.toAbsolutePath());
    }

    private DiagnosticEvaluationHumanReview.Aggregate aggregateSubset(
            List<DiagnosticEvaluationMetrics.ScenarioResult> runScenarios,
            List<DiagnosticEvaluationDataset.Scenario> referenceScenarios,
            List<DiagnosticEvaluationHumanReview.Assessment> assessments) {
        var scenarioIds = referenceScenarios.stream()
                .map(DiagnosticEvaluationDataset.Scenario::id)
                .collect(java.util.stream.Collectors.toSet());
        List<DiagnosticEvaluationHumanReview.Assessment> subset = assessments.stream()
                .filter(assessment -> scenarioIds.contains(assessment.scenarioId()))
                .toList();
        return DiagnosticEvaluationHumanReview.aggregate(runScenarios, referenceScenarios, subset);
    }

    private DiagnosticEvaluationDataset.DocumentFixture loadDocumentFixture(String fixtureName)
            throws IOException {
        if (!"knowledge-search-relevance-v1.json".equals(fixtureName)) {
            throw new IllegalArgumentException("The diagnostic reference set must use the pinned document fixture.");
        }
        try (InputStream input = getClass().getResourceAsStream("/" + fixtureName)) {
            if (input == null) {
                throw new IOException("The synthetic diagnostic document fixture is missing.");
            }
            KnowledgeRagEvaluationDataset.DocumentFixture fixture =
                    objectMapper.readValue(input, KnowledgeRagEvaluationDataset.DocumentFixture.class);
            return new DiagnosticEvaluationDataset.DocumentFixture(
                    fixture.version(),
                    fixture.documents().stream()
                            .map(document -> new DiagnosticEvaluationDataset.ReferenceDocument(
                                    document.id(), document.title()))
                            .toList());
        }
    }

    private static Path requiredPath(String environmentVariable) {
        String path = System.getenv(environmentVariable);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException(environmentVariable + " must point to a file.");
        }
        return Path.of(path);
    }

    private static Path optionalOutputPath(String runId) {
        String path = System.getenv("ASSISTIA_DIAGNOSTIC_EVALUATION_REVIEW_REPORT");
        return path == null || path.isBlank()
                ? Path.of("target", "diagnostic-evaluation", "human-review-" + runId + ".json")
                : Path.of(path);
    }
}
