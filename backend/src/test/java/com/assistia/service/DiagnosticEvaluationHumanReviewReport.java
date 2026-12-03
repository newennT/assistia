package com.assistia.service;

import java.util.List;
import java.util.Map;

record DiagnosticEvaluationHumanReviewReport(
        String sourceRunId,
        String sourceReportPath,
        String annotationsPath,
        String reviewedAt,
        int referenceSetVersion,
        DiagnosticEvaluationHumanReview.Aggregate overall,
        Map<String, DiagnosticEvaluationHumanReview.Aggregate> byDomain,
        Map<String, DiagnosticEvaluationHumanReview.Aggregate> byDifficulty,
        List<DiagnosticEvaluationHumanReview.Assessment> assessments) {
}
