package com.assistia.service;

import java.util.List;

record DiagnosticEvaluationHumanReviewInput(
        int version,
        String runId,
        int referenceSetVersion,
        List<DiagnosticEvaluationHumanReview.Assessment> assessments) {
}
