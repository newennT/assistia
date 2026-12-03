package com.assistia.service;

import java.util.List;
import java.util.Map;

record KnowledgeRagEvaluationReport(
        String runId,
        String evaluatedAt,
        int referenceSetVersion,
        int documentFixtureVersion,
        String generationModel,
        String embeddingModel,
        int contextMaxFragments,
        int contextMaxCharacters,
        int questionCount,
        String status,
        KnowledgeRagEvaluationMetrics.Aggregate overall,
        Map<String, KnowledgeRagEvaluationMetrics.Aggregate> byCategory,
        List<KnowledgeRagEvaluationMetrics.QuestionResult> questions,
        RunComparison comparison) {

    record RunComparison(
            String baselineRunId,
            String baselineGenerationModel,
            String baselineEmbeddingModel,
            MetricDelta overall,
            Map<String, MetricDelta> byCategory) {
    }

    record MetricDelta(
            Double behaviorAccuracy,
            Double correctAnswerRate,
            Double unjustifiedAbstentionRate,
            Double overAnswerRate,
            Double correctAbstentionRate,
            Double citationPrecision,
            Double citationRecall,
            Double technicalSourceValidity,
            Double apiSourceValidity) {
    }
}
