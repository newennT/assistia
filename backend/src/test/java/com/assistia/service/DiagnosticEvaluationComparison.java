package com.assistia.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DiagnosticEvaluationComparison {
    private DiagnosticEvaluationComparison() {
    }

    static DiagnosticEvaluationReport.RunComparison compare(
            DiagnosticEvaluationReport baseline,
            int referenceSetVersion,
            int documentFixtureVersion,
            List<String> scenarioIds,
            DiagnosticEvaluationMetrics.Aggregate currentOverall,
            Map<String, DiagnosticEvaluationMetrics.Aggregate> currentByDomain,
            Map<String, DiagnosticEvaluationMetrics.Aggregate> currentByDifficulty) {
        if (baseline == null || !"COMPLETE".equals(baseline.status())) {
            return null;
        }
        List<String> baselineScenarioIds = baseline.scenarios().stream()
                .map(DiagnosticEvaluationMetrics.ScenarioResult::scenarioId)
                .toList();
        if (baseline.referenceSetVersion() != referenceSetVersion
                || baseline.documentFixtureVersion() != documentFixtureVersion
                || !scenarioIds.equals(baselineScenarioIds)) {
            throw new IllegalArgumentException("The diagnostic baseline uses a different reference set.");
        }
        return new DiagnosticEvaluationReport.RunComparison(
                baseline.runId(),
                baseline.generationModel(),
                difference(currentOverall, baseline.overall()),
                compareGroups(currentByDomain, baseline.byDomain()),
                compareGroups(currentByDifficulty, baseline.byDifficulty()));
    }

    private static Map<String, DiagnosticEvaluationReport.MetricDelta> compareGroups(
            Map<String, DiagnosticEvaluationMetrics.Aggregate> current,
            Map<String, DiagnosticEvaluationMetrics.Aggregate> baseline) {
        if (!current.keySet().equals(baseline.keySet())) {
            throw new IllegalArgumentException("The diagnostic baseline is missing evaluation groups.");
        }
        Map<String, DiagnosticEvaluationReport.MetricDelta> deltas = new LinkedHashMap<>();
        current.forEach((key, value) -> deltas.put(key, difference(value, baseline.get(key))));
        return Map.copyOf(deltas);
    }

    private static DiagnosticEvaluationReport.MetricDelta difference(
            DiagnosticEvaluationMetrics.Aggregate current,
            DiagnosticEvaluationMetrics.Aggregate baseline) {
        return new DiagnosticEvaluationReport.MetricDelta(
                delta(current.averageToolCalls(), baseline.averageToolCalls()),
                delta(current.toolSelectionPrecision(), baseline.toolSelectionPrecision()),
                delta(current.requiredToolRecall(), baseline.requiredToolRecall()),
                delta(current.invalidToolCallRate(), baseline.invalidToolCallRate()),
                delta(current.citationValidityRate(), baseline.citationValidityRate()),
                delta(current.expectedSourceRecall(), baseline.expectedSourceRecall()),
                delta(current.backendSourceValidityRate(), baseline.backendSourceValidityRate()),
                current.unnecessaryToolCallCount() - baseline.unnecessaryToolCallCount(),
                current.repeatedToolCallCount() - baseline.repeatedToolCallCount(),
                current.repeatedToolExecutionCount() - baseline.repeatedToolExecutionCount(),
                current.parameterFailureCount() - baseline.parameterFailureCount(),
                current.nonExecutedToolCallCount() - baseline.nonExecutedToolCallCount(),
                current.budgetRejectedToolCallCount() - baseline.budgetRejectedToolCallCount(),
                current.errorCount() - baseline.errorCount(),
                current.deterministicGateFailureCount() - baseline.deterministicGateFailureCount(),
                current.invalidSourceCount() - baseline.invalidSourceCount());
    }

    private static Double delta(Double current, Double baseline) {
        return current == null || baseline == null ? null : current - baseline;
    }
}
