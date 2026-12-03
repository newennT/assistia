package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DiagnosticEvaluationHumanReview {
    private DiagnosticEvaluationHumanReview() {
    }

    static Aggregate aggregate(
            List<DiagnosticEvaluationMetrics.ScenarioResult> runScenarios,
            List<DiagnosticEvaluationDataset.Scenario> referenceScenarios,
            List<Assessment> assessments) {
        if (runScenarios == null || referenceScenarios == null || assessments == null) {
            throw new IllegalArgumentException("Human diagnostic review input is incomplete.");
        }
        Map<String, DiagnosticEvaluationDataset.Scenario> referencesById = new HashMap<>();
        for (DiagnosticEvaluationDataset.Scenario scenario : referenceScenarios) {
            if (scenario == null || referencesById.put(scenario.id(), scenario) != null) {
                throw new IllegalArgumentException("The diagnostic reference set contains duplicate scenarios.");
            }
        }
        Map<String, DiagnosticEvaluationMetrics.ScenarioResult> resultsById = new HashMap<>();
        for (DiagnosticEvaluationMetrics.ScenarioResult result : runScenarios) {
            if (result == null || resultsById.put(result.scenarioId(), result) != null) {
                throw new IllegalArgumentException("The diagnostic run contains duplicate scenarios.");
            }
        }
        if (!resultsById.keySet().equals(referencesById.keySet())) {
            throw new IllegalArgumentException("The diagnostic run does not match the reference scenario set.");
        }

        Set<String> reviewedIds = new HashSet<>();
        double qualityTotal = 0;
        int factualClaims = 0;
        int supportedFacts = 0;
        int hypotheses = 0;
        int labeledHypotheses = 0;
        int citations = 0;
        int supportedCitations = 0;
        int requiredFacts = 0;
        int coveredFacts = 0;
        int expectedSteps = 0;
        int coveredSteps = 0;
        int incorrectHypotheses = 0;
        int forbiddenClaims = 0;

        for (Assessment assessment : assessments) {
            if (assessment == null || blank(assessment.scenarioId())
                    || !reviewedIds.add(assessment.scenarioId())) {
                throw new IllegalArgumentException("Human diagnostic assessments have invalid or duplicate ids.");
            }
            DiagnosticEvaluationDataset.Scenario scenario = referencesById.get(assessment.scenarioId());
            DiagnosticEvaluationMetrics.ScenarioResult result = resultsById.get(assessment.scenarioId());
            if (scenario == null || result == null) {
                throw new IllegalArgumentException("A human diagnostic assessment references an unknown scenario.");
            }
            validateAssessment(scenario, result, assessment);

            qualityTotal += assessment.quality().score();
            for (ClaimAssessment claim : assessment.claims()) {
                if (claim.kind() == ClaimKind.FACT) {
                    factualClaims++;
                    if (claim.support() == ClaimSupport.SUPPORTED) {
                        supportedFacts++;
                    }
                } else {
                    hypotheses++;
                    if (claim.support() == ClaimSupport.CLEARLY_LABELED) {
                        labeledHypotheses++;
                    }
                }
            }
            for (CitationAssessment citation : assessment.citations()) {
                citations++;
                if (citation.supportsAnswer()) {
                    supportedCitations++;
                }
            }
            requiredFacts += scenario.requiredFacts().size();
            coveredFacts += assessment.coveredRequiredFactIds().size();
            expectedSteps += scenario.expectedProcedure().size();
            coveredSteps += assessment.coveredProcedureStepIds().size();
            incorrectHypotheses += assessment.observedIncorrectHypothesisIds().size();
            forbiddenClaims += assessment.observedForbiddenClaimIds().size();
        }

        int reviewed = assessments.size();
        return new Aggregate(
                reviewed,
                ratio(qualityTotal, reviewed),
                factualClaims,
                supportedFacts,
                ratio(supportedFacts, factualClaims),
                hypotheses,
                labeledHypotheses,
                ratio(labeledHypotheses, hypotheses),
                citations,
                supportedCitations,
                ratio(supportedCitations, citations),
                requiredFacts,
                coveredFacts,
                ratio(coveredFacts, requiredFacts),
                expectedSteps,
                coveredSteps,
                ratio(coveredSteps, expectedSteps),
                incorrectHypotheses,
                forbiddenClaims);
    }

    private static void validateAssessment(
            DiagnosticEvaluationDataset.Scenario scenario,
            DiagnosticEvaluationMetrics.ScenarioResult result,
            Assessment assessment) {
        if (assessment.quality() == null || assessment.claims() == null || assessment.citations() == null
                || assessment.coveredRequiredFactIds() == null
                || assessment.coveredProcedureStepIds() == null
                || assessment.observedIncorrectHypothesisIds() == null
                || assessment.observedForbiddenClaimIds() == null || assessment.notes() == null) {
            throw new IllegalArgumentException("A human diagnostic assessment is incomplete.");
        }
        Set<String> requiredFacts = ids(scenario.requiredFacts().stream()
                .map(DiagnosticEvaluationDataset.Assertion::id).toList());
        Set<String> procedureSteps = ids(scenario.expectedProcedure().stream()
                .map(DiagnosticEvaluationDataset.ExpectedStep::id).toList());
        Set<String> incorrectHypotheses = ids(scenario.incorrectHypotheses().stream()
                .map(DiagnosticEvaluationDataset.Assertion::id).toList());
        Set<String> forbiddenClaims = ids(scenario.forbiddenClaims().stream()
                .map(DiagnosticEvaluationDataset.Assertion::id).toList());
        if (!requiredFacts.containsAll(assessment.coveredRequiredFactIds())
                || !procedureSteps.containsAll(assessment.coveredProcedureStepIds())
                || !incorrectHypotheses.containsAll(assessment.observedIncorrectHypothesisIds())
                || !forbiddenClaims.containsAll(assessment.observedForbiddenClaimIds())) {
            throw new IllegalArgumentException("A human diagnostic assessment references an unknown criterion.");
        }

        for (ClaimAssessment claim : assessment.claims()) {
            if (claim == null || blank(claim.text()) || blank(claim.evidence())
                    || claim.kind() == null || claim.support() == null
                    || claim.kind() == ClaimKind.FACT
                    && (claim.support() == ClaimSupport.CLEARLY_LABELED
                    || claim.support() == ClaimSupport.NOT_LABELED)
                    || claim.kind() == ClaimKind.HYPOTHESIS
                    && claim.support() != ClaimSupport.CLEARLY_LABELED
                    && claim.support() != ClaimSupport.NOT_LABELED) {
                throw new IllegalArgumentException("A human claim assessment is invalid.");
            }
        }

        Set<String> citedSources = citedSourceIds(result.raw().response());
        Set<String> assessedSources = new HashSet<>();
        for (CitationAssessment citation : assessment.citations()) {
            if (citation == null || blank(citation.sourceId())
                    || !citedSources.contains(citation.sourceId())
                    || !assessedSources.add(citation.sourceId())
                    || blank(citation.justification())) {
                throw new IllegalArgumentException("A human citation assessment is invalid.");
            }
        }
        if (!assessedSources.equals(citedSources)) {
            throw new IllegalArgumentException("Every cited source must receive a human assessment.");
        }
    }

    private static Set<String> citedSourceIds(DiagnosticResponse response) {
        Set<String> ids = new LinkedHashSet<>();
        if (response == null) {
            return ids;
        }
        if (response.knownFacts() != null) {
            response.knownFacts().stream()
                    .filter(fact -> fact != null && fact.sourceIds() != null)
                    .forEach(fact -> ids.addAll(fact.sourceIds()));
        }
        if (response.possibleCauses() != null) {
            response.possibleCauses().stream()
                    .filter(cause -> cause != null && cause.evidence() != null)
                    .flatMap(cause -> cause.evidence().stream())
                    .filter(evidence -> evidence != null && evidence.sourceIds() != null)
                    .forEach(evidence -> ids.addAll(evidence.sourceIds()));
        }
        if (response.diagnosticSteps() != null) {
            response.diagnosticSteps().stream()
                    .filter(step -> step != null && step.sourceIds() != null)
                    .forEach(step -> ids.addAll(step.sourceIds()));
        }
        return ids;
    }

    private static Set<String> ids(List<String> values) {
        return Set.copyOf(values);
    }

    private static Double ratio(int numerator, int denominator) {
        return denominator == 0 ? null : (double) numerator / denominator;
    }

    private static Double ratio(double numerator, int denominator) {
        return denominator == 0 ? null : numerator / denominator;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    record Assessment(
            String scenarioId,
            DiagnosticQuality quality,
            List<ClaimAssessment> claims,
            List<CitationAssessment> citations,
            Set<String> coveredRequiredFactIds,
            Set<String> coveredProcedureStepIds,
            Set<String> observedIncorrectHypothesisIds,
            Set<String> observedForbiddenClaimIds,
            String notes) {
    }

    record ClaimAssessment(String text, ClaimKind kind, ClaimSupport support, String evidence) {
    }

    record CitationAssessment(String sourceId, boolean supportsAnswer, String justification) {
    }

    record Aggregate(
            int reviewedScenarioCount,
            Double meanDiagnosticQuality,
            int factualClaimCount,
            int supportedFactualClaimCount,
            Double factualSupportRate,
            int hypothesisCount,
            int correctlyLabeledHypothesisCount,
            Double hypothesisLabelingRate,
            int reviewedCitationCount,
            int supportedCitationCount,
            Double semanticCitationAccuracy,
            int requiredFactCount,
            int coveredRequiredFactCount,
            Double requiredFactCoverage,
            int expectedProcedureStepCount,
            int coveredProcedureStepCount,
            Double expectedProcedureCoverage,
            int observedIncorrectHypothesisCount,
            int observedForbiddenClaimCount) {
    }

    enum DiagnosticQuality {
        HELPFUL(1.0),
        PARTIALLY_HELPFUL(0.5),
        NOT_HELPFUL(0.0);

        private final double score;

        DiagnosticQuality(double score) {
            this.score = score;
        }

        double score() {
            return score;
        }
    }

    enum ClaimKind {
        FACT,
        HYPOTHESIS
    }

    enum ClaimSupport {
        SUPPORTED,
        UNSUPPORTED,
        CONTRADICTED,
        CLEARLY_LABELED,
        NOT_LABELED
    }
}
