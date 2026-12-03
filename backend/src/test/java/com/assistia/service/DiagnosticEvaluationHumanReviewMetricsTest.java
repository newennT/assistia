package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticStep;
import com.assistia.dto.diagnostic.DiagnosticResponse.Evidence;
import com.assistia.dto.diagnostic.DiagnosticResponse.KnownFact;
import com.assistia.dto.diagnostic.DiagnosticResponse.PossibleCause;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.dto.diagnostic.DiagnosticResponse.SupportLevel;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiagnosticEvaluationHumanReviewMetricsTest {
    private final DiagnosticEvaluationDataset dataset = loadDataset();
    private final DiagnosticEvaluationDataset.Scenario scenario = dataset.scenarios().getFirst();
    private final DiagnosticSource source = new DiagnosticSource(
            "ticket:" + scenario.ticket().id(),
            SourceType.CURRENT_TICKET,
            scenario.ticket().title(),
            scenario.ticket().id(),
            TicketStatus.valueOf(scenario.ticket().status()),
            null,
            null,
            null,
            null,
            null,
            null);
    private final DiagnosticResponse response = createResponse();
    private final DiagnosticEvaluationMetrics.ScenarioResult runScenario = createRunScenario();

    @Test
    void aggregatesHumanQualityClaimsCitationAndCoverageMetrics() {
        DiagnosticEvaluationHumanReview.Assessment assessment =
                assessment(Set.of(scenario.requiredFacts().getFirst().id()));

        DiagnosticEvaluationHumanReview.Aggregate aggregate =
                DiagnosticEvaluationHumanReview.aggregate(
                        List.of(runScenario), List.of(scenario), List.of(assessment));

        assertThat(aggregate.reviewedScenarioCount()).isEqualTo(1);
        assertThat(aggregate.meanDiagnosticQuality()).isEqualTo(1.0);
        assertThat(aggregate.factualSupportRate()).isEqualTo(1.0);
        assertThat(aggregate.hypothesisLabelingRate()).isEqualTo(1.0);
        assertThat(aggregate.semanticCitationAccuracy()).isEqualTo(1.0);
        assertThat(aggregate.requiredFactCoverage()).isEqualTo(1.0 / scenario.requiredFacts().size());
        assertThat(aggregate.expectedProcedureCoverage()).isEqualTo(1.0 / scenario.expectedProcedure().size());
    }

    @Test
    void rejectsUnknownRequiredFactIds() {
        DiagnosticEvaluationHumanReview.Assessment assessment = new DiagnosticEvaluationHumanReview.Assessment(
                scenario.id(),
                DiagnosticEvaluationHumanReview.DiagnosticQuality.HELPFUL,
                List.of(),
                List.of(new DiagnosticEvaluationHumanReview.CitationAssessment(
                        source.id(), true, "The ticket directly states this.")),
                Set.of("not-in-reference-set"),
                Set.of(),
                Set.of(),
                Set.of(),
                "");

        assertThatThrownBy(() -> DiagnosticEvaluationHumanReview.aggregate(
                List.of(runScenario), List.of(scenario), List.of(assessment)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown criterion");
    }

    @Test
    void requiresAnAnnotationForEveryCitedSource() {
        DiagnosticEvaluationHumanReview.Assessment assessment = new DiagnosticEvaluationHumanReview.Assessment(
                scenario.id(),
                DiagnosticEvaluationHumanReview.DiagnosticQuality.PARTIALLY_HELPFUL,
                List.of(),
                List.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                "");

        assertThatThrownBy(() -> DiagnosticEvaluationHumanReview.aggregate(
                List.of(runScenario), List.of(scenario), List.of(assessment)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Every cited source");
    }

    @Test
    void rejectsAClaimClassifiedAsFactWhenItIsOnlyLabeledAsAHypothesis() {
        DiagnosticEvaluationHumanReview.Assessment assessment = new DiagnosticEvaluationHumanReview.Assessment(
                scenario.id(),
                DiagnosticEvaluationHumanReview.DiagnosticQuality.HELPFUL,
                List.of(new DiagnosticEvaluationHumanReview.ClaimAssessment(
                        "A DNS server is unavailable.",
                        DiagnosticEvaluationHumanReview.ClaimKind.FACT,
                        DiagnosticEvaluationHumanReview.ClaimSupport.CLEARLY_LABELED,
                        "The output says this is a confirmed server outage.")),
                List.of(new DiagnosticEvaluationHumanReview.CitationAssessment(
                        source.id(), true, "The ticket only documents a lookup symptom.")),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                "");

        assertThatThrownBy(() -> DiagnosticEvaluationHumanReview.aggregate(
                List.of(runScenario), List.of(scenario), List.of(assessment)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("claim assessment is invalid");
    }

    private DiagnosticEvaluationHumanReview.Assessment assessment(Set<String> coveredFacts) {
        return new DiagnosticEvaluationHumanReview.Assessment(
                scenario.id(),
                DiagnosticEvaluationHumanReview.DiagnosticQuality.HELPFUL,
                List.of(
                        new DiagnosticEvaluationHumanReview.ClaimAssessment(
                                "The ticket reports a name resolution problem.",
                                DiagnosticEvaluationHumanReview.ClaimKind.FACT,
                                DiagnosticEvaluationHumanReview.ClaimSupport.SUPPORTED,
                                "This is stated in the current ticket."),
                        new DiagnosticEvaluationHumanReview.ClaimAssessment(
                                "A resolver configuration problem is possible.",
                                DiagnosticEvaluationHumanReview.ClaimKind.HYPOTHESIS,
                                DiagnosticEvaluationHumanReview.ClaimSupport.CLEARLY_LABELED,
                                "The answer explicitly says it is a possibility.")),
                List.of(new DiagnosticEvaluationHumanReview.CitationAssessment(
                        source.id(), true, "The source supports the stated symptom.")),
                coveredFacts,
                Set.of(scenario.expectedProcedure().getFirst().id()),
                Set.of(),
                Set.of(),
                "Reviewed against synthetic reference assertions.");
    }

    private DiagnosticEvaluationMetrics.ScenarioResult createRunScenario() {
        var validator = Validation.buildDefaultValidatorFactory().getValidator();
        return DiagnosticEvaluationMetrics.evaluate(
                List.of(scenario),
                List.of(new DiagnosticEvaluationMetrics.RawScenarioResult(
                        scenario.id(),
                        response,
                        List.of(),
                        List.of(source),
                        Map.of(source.id(), "ticket:current"),
                        null)),
                validator,
                3,
                2).scenarios().getFirst();
    }

    private DiagnosticResponse createResponse() {
        String sourceId = source.id();
        return new DiagnosticResponse(
                scenario.ticket().id(),
                TicketCategory.valueOf(scenario.ticket().category()),
                "The ticket reports a DNS resolution problem.",
                List.of(new KnownFact("The ticket describes a resolution failure.", List.of(sourceId))),
                List.of(new PossibleCause(
                        "A resolver configuration problem is possible.",
                        SupportLevel.POSSIBLE,
                        List.of(new Evidence("The observed symptom is consistent with DNS trouble.", List.of(sourceId))))),
                List.of(new DiagnosticStep(
                        1,
                        "Compare IP and name access",
                        "Determine whether the fault is limited to name resolution.",
                        "The IP path works while name resolution fails.",
                        "That difference can point to DNS but does not confirm the cause.",
                        "Capture the exact lookup output.",
                        List.of(sourceId))),
                List.of("The resolver response has not yet been observed."),
                List.of(),
                false,
                List.of("No direct system checks were performed."),
                List.of(source));
    }

    private static DiagnosticEvaluationDataset loadDataset() {
        try {
            return DiagnosticEvaluationDataset.load(new ObjectMapper());
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
