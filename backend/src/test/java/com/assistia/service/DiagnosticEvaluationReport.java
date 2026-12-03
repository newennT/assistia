package com.assistia.service;

import java.util.List;
import java.util.Map;

record DiagnosticEvaluationReport(
        String runId,
        String evaluatedAt,
        int referenceSetVersion,
        int documentFixtureVersion,
        String generationModel,
        int scenarioCount,
        String status,
        DiagnosticEvaluationMetrics.Aggregate overall,
        Map<String, DiagnosticEvaluationMetrics.Aggregate> byDomain,
        Map<String, DiagnosticEvaluationMetrics.Aggregate> byDifficulty,
        List<DiagnosticEvaluationMetrics.ScenarioResult> scenarios,
        RunComparison comparison) {

    static String status(DiagnosticEvaluationMetrics.Aggregate aggregate) {
        if (aggregate.deterministicGateFailureCount() > 0) {
            return "BLOCKED";
        }
        return aggregate.errorCount() > 0 ? "PARTIAL" : "COMPLETE";
    }

    record RunComparison(
            String baselineRunId,
            String baselineGenerationModel,
            MetricDelta overall,
            Map<String, MetricDelta> byDomain,
            Map<String, MetricDelta> byDifficulty) {
    }

    record MetricDelta(
            Double averageToolCalls,
            Double toolSelectionPrecision,
            Double requiredToolRecall,
            Double invalidToolCallRate,
            Double citationValidityRate,
            Double expectedSourceRecall,
            Double backendSourceValidityRate,
            int unnecessaryToolCallCount,
            int repeatedToolCallCount,
            int repeatedToolExecutionCount,
            int parameterFailureCount,
            int nonExecutedToolCallCount,
            int budgetRejectedToolCallCount,
            int errorCount,
            int deterministicGateFailureCount,
            int invalidSourceCount) {
    }
}
