package com.assistia.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiagnosticEvaluationComparisonTest {
    @Test
    void comparesOnlyMatchingCompleteRunsAndReportsMetricDeltas() {
        DiagnosticEvaluationDataset.Scenario scenario = scenario();
        DiagnosticEvaluationMetrics.Aggregate baselineAggregate = aggregate(
                2.0, 0.8, 0.5, 0.2, 0.6, 0.5, 1.0);
        DiagnosticEvaluationMetrics.Aggregate currentAggregate = aggregate(
                1.0, 1.0, 1.0, 0.0, 1.0, 0.75, 1.0);
        DiagnosticEvaluationMetrics.ScenarioResult baselineResult = scenarioResult(scenario);
        DiagnosticEvaluationReport baseline = new DiagnosticEvaluationReport(
                "baseline-run",
                "2026-01-01T00:00:00Z",
                1,
                1,
                "model-a",
                1,
                "COMPLETE",
                baselineAggregate,
                Map.of(scenario.domain().name(), baselineAggregate),
                Map.of(scenario.difficulty().name(), baselineAggregate),
                List.of(baselineResult),
                null);

        DiagnosticEvaluationReport.RunComparison comparison = DiagnosticEvaluationComparison.compare(
                baseline,
                1,
                1,
                List.of(scenario.id()),
                currentAggregate,
                Map.of(scenario.domain().name(), currentAggregate),
                Map.of(scenario.difficulty().name(), currentAggregate));

        assertThat(comparison.baselineRunId()).isEqualTo("baseline-run");
        assertThat(comparison.baselineGenerationModel()).isEqualTo("model-a");
        assertThat(comparison.overall().averageToolCalls()).isEqualTo(-1.0);
        assertThat(comparison.overall().toolSelectionPrecision()).isCloseTo(0.2,
                org.assertj.core.data.Offset.offset(1e-12));
        assertThat(comparison.overall().requiredToolRecall()).isEqualTo(0.5);
        assertThat(comparison.overall().citationValidityRate()).isCloseTo(0.4,
                org.assertj.core.data.Offset.offset(1e-12));
        assertThat(comparison.byDomain()).containsKey(scenario.domain().name());
    }

    @Test
    void ignoresBlockedBaselineAndRejectsMismatchedReferenceVersions() {
        DiagnosticEvaluationDataset.Scenario scenario = scenario();
        DiagnosticEvaluationMetrics.Aggregate aggregate = aggregate(1, 1, 1, 0, 1, 1, 1);
        DiagnosticEvaluationReport blockedBaseline = report(scenario, aggregate, "BLOCKED");

        assertThat(DiagnosticEvaluationComparison.compare(
                blockedBaseline,
                1,
                1,
                List.of(scenario.id()),
                aggregate,
                Map.of(scenario.domain().name(), aggregate),
                Map.of(scenario.difficulty().name(), aggregate))).isNull();
        assertThatThrownBy(() -> DiagnosticEvaluationComparison.compare(
                report(scenario, aggregate, "COMPLETE"),
                2,
                1,
                List.of(scenario.id()),
                aggregate,
                Map.of(scenario.domain().name(), aggregate),
                Map.of(scenario.difficulty().name(), aggregate)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different reference set");
    }

    private DiagnosticEvaluationReport report(
            DiagnosticEvaluationDataset.Scenario scenario,
            DiagnosticEvaluationMetrics.Aggregate aggregate,
            String status) {
        return new DiagnosticEvaluationReport(
                "run",
                "2026-01-01T00:00:00Z",
                1,
                1,
                "model",
                1,
                status,
                aggregate,
                Map.of(scenario.domain().name(), aggregate),
                Map.of(scenario.difficulty().name(), aggregate),
                List.of(scenarioResult(scenario)),
                null);
    }

    private DiagnosticEvaluationMetrics.ScenarioResult scenarioResult(
            DiagnosticEvaluationDataset.Scenario scenario) {
        return new DiagnosticEvaluationMetrics.ScenarioResult(
                scenario.id(),
                scenario.domain(),
                scenario.difficulty(),
                false,
                null,
                1,
                1,
                1,
                1,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                1,
                1.0,
                1.0,
                1,
                1,
                1,
                1,
                0,
                1,
                1,
                List.of(),
                null);
    }

    private DiagnosticEvaluationMetrics.Aggregate aggregate(
            double averageCalls,
            double selectionPrecision,
            double toolRecall,
            double invalidToolCallRate,
            double citationValidity,
            double sourceRecall,
            double sourceValidity) {
        return new DiagnosticEvaluationMetrics.Aggregate(
                1,
                0,
                0,
                averageCalls,
                selectionPrecision,
                toolRecall,
                invalidToolCallRate,
                1,
                2,
                0,
                1,
                citationValidity,
                sourceRecall,
                sourceValidity,
                0,
                0,
                2,
                2,
                0,
                0);
    }

    private DiagnosticEvaluationDataset.Scenario scenario() {
        try {
            return DiagnosticEvaluationDataset.load(new com.fasterxml.jackson.databind.ObjectMapper())
                    .scenarios().getFirst();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
