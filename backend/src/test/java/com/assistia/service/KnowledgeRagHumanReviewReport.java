package com.assistia.service;

import java.util.List;
import java.util.Map;

record KnowledgeRagHumanReviewReport(
        String sourceRunId,
        String sourceRunFile,
        String annotationFile,
        String reviewedAt,
        int referenceSetVersion,
        KnowledgeRagEvaluationMetrics.HumanAggregate overall,
        Map<String, KnowledgeRagEvaluationMetrics.HumanAggregate> byCategory,
        List<KnowledgeRagEvaluationMetrics.HumanAssessment> assessments) {
}

record KnowledgeRagHumanReviewInput(
        int version,
        String runId,
        List<KnowledgeRagEvaluationMetrics.HumanAssessment> assessments) {
}
