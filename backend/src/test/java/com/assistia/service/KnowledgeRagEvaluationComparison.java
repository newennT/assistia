package com.assistia.service;

import java.util.LinkedHashMap;
import java.util.Map;

final class KnowledgeRagEvaluationComparison {
    private KnowledgeRagEvaluationComparison() {
    }

    static KnowledgeRagEvaluationReport.RunComparison compare(
            KnowledgeRagEvaluationReport baseline,
            KnowledgeRagEvaluationMetrics.Aggregate currentOverall,
            Map<String, KnowledgeRagEvaluationMetrics.Aggregate> currentByCategory) {
        if (baseline == null || !"COMPLETE".equals(baseline.status()) || currentOverall.errorCount() > 0) {
            return null;
        }
        Map<String, KnowledgeRagEvaluationReport.MetricDelta> deltas = new LinkedHashMap<>();
        for (var entry : currentByCategory.entrySet()) {
            KnowledgeRagEvaluationMetrics.Aggregate previous = baseline.byCategory().get(entry.getKey());
            if (previous == null) {
                throw new IllegalArgumentException("The baseline report is missing an evaluation category.");
            }
            deltas.put(entry.getKey(), difference(entry.getValue(), previous));
        }
        return new KnowledgeRagEvaluationReport.RunComparison(
                baseline.runId(),
                baseline.generationModel(),
                baseline.embeddingModel(),
                difference(currentOverall, baseline.overall()),
                Map.copyOf(deltas));
    }

    private static KnowledgeRagEvaluationReport.MetricDelta difference(
            KnowledgeRagEvaluationMetrics.Aggregate current,
            KnowledgeRagEvaluationMetrics.Aggregate baseline) {
        return new KnowledgeRagEvaluationReport.MetricDelta(
                delta(current.behaviorAccuracy(), baseline.behaviorAccuracy()),
                delta(current.correctAnswerRate(), baseline.correctAnswerRate()),
                delta(current.unjustifiedAbstentionRate(), baseline.unjustifiedAbstentionRate()),
                delta(current.overAnswerRate(), baseline.overAnswerRate()),
                delta(current.correctAbstentionRate(), baseline.correctAbstentionRate()),
                delta(current.citationPrecision(), baseline.citationPrecision()),
                delta(current.citationRecall(), baseline.citationRecall()),
                delta(current.technicalSourceValidity(), baseline.technicalSourceValidity()),
                delta(current.apiSourceValidity(), baseline.apiSourceValidity()));
    }

    private static Double delta(Double current, Double baseline) {
        return current == null || baseline == null ? null : current - baseline;
    }
}
