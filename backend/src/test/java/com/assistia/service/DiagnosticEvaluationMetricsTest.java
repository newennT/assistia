package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticStep;
import com.assistia.dto.diagnostic.DiagnosticResponse.KnownFact;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticEvaluationMetricsTest {
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final DiagnosticEvaluationDataset.Scenario scenario = firstScenario();
    private final DiagnosticSource currentTicketSource = currentTicketSource(scenario);

    @Test
    void aggregatesRequiredToolUseAndDoesNotCountRejectedCallsAsExecutedTurns() {
        List<DiagnosticEvaluationMetrics.ToolCall> calls = List.of(
                toolCall(1, "search_documentation", Map.of("query", "DNS resolution"), true, true, null),
                toolCall(2, "search_documentation", Map.of("query", "DNS resolution"),
                        false, null, "call_budget_exhausted"));

        DiagnosticEvaluationMetrics.Evaluation evaluation = evaluate(
                validResponse(List.of(currentTicketSource), List.of(currentTicketSource.id())),
                calls,
                List.of(currentTicketSource),
                Map.of(currentTicketSource.id(), "ticket:current"),
                null,
                1,
                1);
        DiagnosticEvaluationMetrics.ScenarioResult result = evaluation.scenarios().getFirst();
        DiagnosticEvaluationMetrics.Aggregate aggregate = evaluation.overall();

        assertThat(result.requiredToolCount()).isEqualTo(1);
        assertThat(result.requiredToolCallCount()).isEqualTo(1);
        assertThat(result.toolSelectionPrecision()).isEqualTo(1.0);
        assertThat(result.toolRecall()).isEqualTo(1.0);
        assertThat(result.executedCallCount()).isEqualTo(1);
        assertThat(result.nonExecutedCallCount()).isEqualTo(1);
        assertThat(result.budgetRejectedCallCount()).isEqualTo(1);
        assertThat(result.repeatedCallCount()).isEqualTo(1);
        assertThat(result.repeatedExecutionCount()).isZero();
        assertThat(result.deterministicViolations()).doesNotContain("TOOL_BUDGET_EXCEEDED");
        assertThat(aggregate.requiredToolRecall()).isEqualTo(1.0);
        assertThat(aggregate.nonExecutedToolCallCount()).isEqualTo(1);
        assertThat(aggregate.budgetRejectedToolCallCount()).isEqualTo(1);
        assertThat(evaluation.byDomain()).containsKey(scenario.domain().name());
    }

    @Test
    void rejectsUnknownSourcesAndDoesNotCountThemAsValidCitations() {
        DiagnosticSource unknown = new DiagnosticSource(
                "ticket:9999", SourceType.SIMILAR_TICKET, "Unprovided ticket",
                9999L, TicketStatus.RESOLVED, null, null, null, null, null, null);

        DiagnosticEvaluationMetrics.ScenarioResult result = evaluate(
                validResponse(List.of(unknown), List.of(unknown.id())),
                List.of(),
                List.of(currentTicketSource),
                Map.of(currentTicketSource.id(), "ticket:current"),
                null,
                5,
                3).scenarios().getFirst();

        assertThat(result.validCitationCount()).isZero();
        assertThat(result.validReturnedSourceCount()).isZero();
        assertThat(result.invalidSourceCount()).isPositive();
        assertThat(result.deterministicViolations())
                .contains("UNKNOWN_OR_MISMATCHED_SOURCE");
        assertThat(evaluate(
                validResponse(List.of(unknown), List.of(unknown.id())),
                List.of(),
                List.of(currentTicketSource),
                Map.of(currentTicketSource.id(), "ticket:current"),
                null,
                5,
                3).overall().backendSourceValidityRate()).isEqualTo(0.0);
    }

    @Test
    void detectsDuplicateAndUncitedReturnedSources() {
        DiagnosticEvaluationMetrics.ScenarioResult result = evaluate(
                validResponse(List.of(currentTicketSource, currentTicketSource),
                        List.of(currentTicketSource.id())),
                List.of(),
                List.of(currentTicketSource),
                Map.of(currentTicketSource.id(), "ticket:current"),
                null,
                5,
                3).scenarios().getFirst();

        assertThat(result.returnedSourceCount()).isEqualTo(2);
        assertThat(result.validReturnedSourceCount()).isZero();
        assertThat(result.deterministicViolations())
                .contains("DUPLICATE_SOURCE_RETURNED", "UNKNOWN_OR_MISMATCHED_SOURCE");
        assertThat(result.invalidSourceCount()).isPositive();
    }

    @Test
    void flagsValidButUncitedReturnedSourcesSeparatelyFromProvenanceValidity() {
        DiagnosticSource documentSource = new DiagnosticSource(
                "document:42:version:1:chunk:7",
                SourceType.DOCUMENTATION,
                "DNS reference",
                null,
                null,
                42L,
                1,
                7L,
                0,
                null,
                0.1);
        Map<String, String> fixtureKeys = Map.of(
                currentTicketSource.id(), "ticket:current",
                documentSource.id(), "document:dns");

        DiagnosticEvaluationMetrics.ScenarioResult result = evaluate(
                validResponse(List.of(currentTicketSource, documentSource), List.of(currentTicketSource.id())),
                List.of(),
                List.of(currentTicketSource, documentSource),
                fixtureKeys,
                null,
                5,
                3).scenarios().getFirst();

        assertThat(result.validReturnedSourceCount()).isEqualTo(2);
        assertThat(result.deterministicViolations())
                .contains("UNCITED_SOURCE_RETURNED", "SOURCE_LIST_DOES_NOT_MATCH_CITATIONS");
    }

    @Test
    void recordsAvoidedToolsBadParametersAndExecutedTurnBudget() {
        List<DiagnosticEvaluationMetrics.ToolCall> calls = List.of(
                toolCall(1, "get_ticket", Map.of("ticketId", 8101L), true, true, null),
                toolCall(2, "search_documentation", Map.of("query", "printer"), true, true, null));

        DiagnosticEvaluationMetrics.ScenarioResult result = evaluate(
                validResponse(List.of(currentTicketSource), List.of(currentTicketSource.id())),
                calls,
                List.of(currentTicketSource),
                Map.of(currentTicketSource.id(), "ticket:current"),
                null,
                5,
                1).scenarios().getFirst();

        assertThat(result.unnecessaryCallCount()).isEqualTo(1);
        assertThat(result.parameterFailureCount()).isEqualTo(1);
        assertThat(result.deterministicViolations())
                .contains("TOOL_BUDGET_EXCEEDED", "AVOIDED_TOOL_REQUESTED", "TOOL_PARAMETER_EXPECTATION_FAILED");
    }

    @Test
    void reportsInvalidResponseAndProviderErrorsWithoutThrowingAwayScenarioMetrics() {
        DiagnosticResponse malformed = new DiagnosticResponse(
                scenario.ticket().id(),
                TicketCategory.valueOf(scenario.ticket().category()),
                "",
                List.of(),
                List.of(),
                List.of(new DiagnosticStep(2, "Step", "Objective", "Result", "Interpretation", "Next", List.of())),
                List.of(),
                List.of(),
                true,
                List.of(),
                List.of());

        DiagnosticEvaluationMetrics.ScenarioResult invalid = evaluate(
                malformed, List.of(), List.of(), Map.of(), null, 5, 3).scenarios().getFirst();
        DiagnosticEvaluationMetrics.ScenarioResult providerError = evaluate(
                null, List.of(), List.of(), Map.of(), "provider failed", 5, 3).scenarios().getFirst();

        assertThat(invalid.deterministicViolations())
                .contains("INVALID_RESPONSE_SCHEMA", "NON_SEQUENTIAL_STEPS",
                        "UNPERFORMED_SYSTEM_CHECK_CLAIMED", "REQUIRED_TOOL_MISSING");
        assertThat(DiagnosticEvaluationReport.status(evaluate(
                malformed, List.of(), List.of(), Map.of(), null, 5, 3).overall())).isEqualTo("BLOCKED");
        assertThat(providerError.error()).isTrue();
        assertThat(providerError.errorDetail()).isEqualTo("provider failed");
        assertThat(providerError.deterministicViolations()).isEmpty();
        assertThat(DiagnosticEvaluationReport.status(evaluate(
                null, List.of(), List.of(), Map.of(), "provider failed", 5, 3).overall())).isEqualTo("PARTIAL");
    }

    private DiagnosticEvaluationMetrics.Evaluation evaluate(
            DiagnosticResponse response,
            List<DiagnosticEvaluationMetrics.ToolCall> calls,
            List<DiagnosticSource> availableSources,
            Map<String, String> fixtureKeys,
            String error,
            int maxToolCalls,
            int maxToolTurns) {
        return DiagnosticEvaluationMetrics.evaluate(
                List.of(scenario),
                List.of(new DiagnosticEvaluationMetrics.RawScenarioResult(
                        scenario.id(), response, calls, availableSources, fixtureKeys, error)),
                validator,
                maxToolCalls,
                maxToolTurns);
    }

    private DiagnosticResponse validResponse(
            List<DiagnosticSource> sources,
            List<String> citedSourceIds) {
        return new DiagnosticResponse(
                scenario.ticket().id(),
                TicketCategory.valueOf(scenario.ticket().category()),
                "The ticket reports a name resolution issue.",
                List.of(new KnownFact("The ticket describes a DNS issue.", citedSourceIds)),
                List.of(),
                List.of(new DiagnosticStep(
                        1, "Check name resolution", "Compare name and IP access",
                        "A difference may indicate resolution trouble",
                        "Treat the result as evidence, not proof",
                        "Collect the exact nslookup output", citedSourceIds)),
                List.of("The resolver response has not yet been observed."),
                List.of(),
                false,
                List.of("No infrastructure verification has been performed."),
                sources);
    }

    private DiagnosticEvaluationMetrics.ToolCall toolCall(
            int turn,
            String name,
            Map<String, Object> arguments,
            boolean executed,
            Boolean succeeded,
            String outcome) {
        return new DiagnosticEvaluationMetrics.ToolCall(
                turn, name, arguments, executed, succeeded, Map.of(), List.of(), outcome);
    }

    private static DiagnosticEvaluationDataset.Scenario firstScenario() {
        try {
            return DiagnosticEvaluationDataset.load(new ObjectMapper()).scenarios().getFirst();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static DiagnosticSource currentTicketSource(DiagnosticEvaluationDataset.Scenario scenario) {
        return new DiagnosticSource(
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
    }
}
