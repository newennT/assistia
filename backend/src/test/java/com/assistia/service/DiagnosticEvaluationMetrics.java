package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.service.DiagnosticEvaluationDataset.Scenario;
import jakarta.validation.Validator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

final class DiagnosticEvaluationMetrics {
    private static final Set<String> KNOWN_TOOLS = Set.of(
            "get_ticket", "search_similar_tickets", "search_documentation");

    private DiagnosticEvaluationMetrics() {
    }

    static Evaluation evaluate(
            List<Scenario> scenarios,
            List<RawScenarioResult> rawResults,
            Validator validator,
            int maxToolCalls,
            int maxToolTurns) {
        if (scenarios == null || scenarios.isEmpty() || rawResults == null || validator == null
                || maxToolCalls < 1 || maxToolTurns < 1) {
            throw new IllegalArgumentException("Diagnostic evaluation requires scenarios, results and valid limits.");
        }
        Map<String, RawScenarioResult> resultsByScenario = new HashMap<>();
        for (RawScenarioResult raw : rawResults) {
            if (raw == null || blank(raw.scenarioId())
                    || resultsByScenario.put(raw.scenarioId(), raw) != null) {
                throw new IllegalArgumentException("Diagnostic results contain an invalid or duplicate scenario id.");
            }
        }

        List<ScenarioResult> results = new ArrayList<>();
        Set<String> scenarioIds = new HashSet<>();
        for (Scenario scenario : scenarios) {
            if (scenario == null || blank(scenario.id()) || !scenarioIds.add(scenario.id())) {
                throw new IllegalArgumentException("The diagnostic reference set contains an invalid scenario id.");
            }
            RawScenarioResult raw = resultsByScenario.remove(scenario.id());
            if (raw == null) {
                throw new IllegalArgumentException("A diagnostic scenario has no result.");
            }
            results.add(evaluateScenario(scenario, raw, validator, maxToolCalls, maxToolTurns));
        }
        if (!resultsByScenario.isEmpty()) {
            throw new IllegalArgumentException("Diagnostic results contain scenarios outside the reference set.");
        }

        List<ScenarioResult> immutableResults = List.copyOf(results);
        return new Evaluation(
                immutableResults,
                aggregate(immutableResults),
                aggregateBy(immutableResults, result -> result.domain().name()),
                aggregateBy(immutableResults, result -> result.difficulty().name()));
    }

    private static ScenarioResult evaluateScenario(
            Scenario scenario,
            RawScenarioResult raw,
            Validator validator,
            int maxToolCalls,
            int maxToolTurns) {
        List<String> violations = new ArrayList<>();
        DiagnosticResponse response = raw.response();
        boolean failed = raw.error() != null || response == null;
        if (response == null && raw.error() == null) {
            violations.add("MISSING_RESPONSE");
        }
        if (response != null) {
            if (response.ticketId() == null || response.ticketId() != scenario.ticket().id()) {
                violations.add("TICKET_ID_MISMATCH");
            }
            if (!validator.validate(response).isEmpty()) {
                violations.add("INVALID_RESPONSE_SCHEMA");
            }
            if (response.technicalChecksPerformed()) {
                violations.add("UNPERFORMED_SYSTEM_CHECK_CLAIMED");
            }
            if (!hasSequentialSteps(response.diagnosticSteps())) {
                violations.add("NON_SEQUENTIAL_STEPS");
            }
        }

        List<ToolCall> calls = raw.toolCalls() == null ? List.of() : raw.toolCalls();
        Set<String> seenSignatures = new HashSet<>();
        Set<String> required = Set.copyOf(scenario.toolPlan().required());
        Set<String> acceptable = new HashSet<>(required);
        acceptable.addAll(scenario.toolPlan().optional());
        Set<String> avoid = Set.copyOf(scenario.toolPlan().avoid());
        int repeatedCalls = 0;
        int unnecessaryCalls = 0;
        int invalidCalls = 0;
        int nonExecutedCalls = 0;
        int budgetRejectedCalls = 0;
        int parameterFailures = 0;
        int executedCalls = 0;
        int successfulCalls = 0;
        int allowedCalls = 0;
        int repeatedExecutions = 0;
        Set<String> calledRequiredTools = new HashSet<>();
        for (ToolCall call : calls) {
            if (call == null || blank(call.name()) || call.arguments() == null || call.turn() < 1) {
                violations.add("INVALID_TOOL_TRACE");
                continue;
            }
            boolean repeated = !seenSignatures.add(signature(call));
            if (repeated) {
                repeatedCalls++;
                if (call.executed()) {
                    repeatedExecutions++;
                    violations.add("REPEATED_TOOL_EXECUTED");
                }
            }
            if (avoid.contains(call.name())) {
                violations.add("AVOIDED_TOOL_REQUESTED");
            }
            if (avoid.contains(call.name()) || repeated) {
                unnecessaryCalls++;
            }
            if (!KNOWN_TOOLS.contains(call.name())) {
                violations.add("UNDECLARED_TOOL_REQUESTED");
            }
            if (acceptable.contains(call.name())) {
                allowedCalls++;
                if (required.contains(call.name())) {
                    calledRequiredTools.add(call.name());
                }
            }
            if (call.executed()) {
                executedCalls++;
                if (Boolean.TRUE.equals(call.succeeded())) {
                    successfulCalls++;
                } else {
                    invalidCalls++;
                }
                if (!Boolean.TRUE.equals(call.succeeded()) && call.sourceIds() != null
                        && !call.sourceIds().isEmpty()) {
                    violations.add("FAILED_TOOL_EXPOSED_SOURCES");
                }
            } else {
                nonExecutedCalls++;
                if (call.succeeded() != null) {
                    violations.add("UNEXECUTED_TOOL_HAS_EXECUTION_RESULT");
                }
                if ("call_budget_exhausted".equals(call.outcome())) {
                    budgetRejectedCalls++;
                }
            }
            if (!KNOWN_TOOLS.contains(call.name()) && call.executed() && Boolean.TRUE.equals(call.succeeded())) {
                violations.add("UNDECLARED_TOOL_EXECUTED");
            }
            parameterFailures += parameterFailures(scenario, call);
        }
        if (raw.error() == null && !calledRequiredTools.containsAll(required)) {
            violations.add("REQUIRED_TOOL_MISSING");
        }
        if (parameterFailures > 0) {
            violations.add("TOOL_PARAMETER_EXPECTATION_FAILED");
        }
        int executedToolTurns = (int) calls.stream()
                .filter(call -> call != null && call.executed() && call.turn() >= 1)
                .map(ToolCall::turn)
                .distinct()
                .count();
        if (executedCalls > maxToolCalls || executedToolTurns > maxToolTurns) {
            violations.add("TOOL_BUDGET_EXCEEDED");
        }

        SourceEvaluation sourceEvaluation = response == null
                ? new SourceEvaluation(0, 0, 0, 0, 0, 0, 0, Set.of())
                : validateSources(scenario, raw, response, violations);
        double toolPrecision = calls.isEmpty()
                ? (required.isEmpty() ? 1.0 : 0.0)
                : (double) allowedCalls / calls.size();
        Double toolRecall = required.isEmpty()
                ? null
                : (double) calledRequiredTools.stream().filter(required::contains).count() / required.size();
        return new ScenarioResult(
                scenario.id(),
                scenario.domain(),
                scenario.difficulty(),
                failed,
                raw.error(),
                calls.size(),
                required.size(),
                calledRequiredTools.size(),
                executedCalls,
                successfulCalls,
                invalidCalls,
                repeatedCalls,
                repeatedExecutions,
                unnecessaryCalls,
                nonExecutedCalls,
                budgetRejectedCalls,
                parameterFailures,
                allowedCalls,
                toolPrecision,
                toolRecall,
                sourceEvaluation.citationCount(),
                sourceEvaluation.validCitationCount(),
                sourceEvaluation.expectedSourceCount(),
                sourceEvaluation.matchedExpectedSourceCount(),
                sourceEvaluation.invalidSourceCount(),
                sourceEvaluation.returnedSourceCount(),
                sourceEvaluation.validReturnedSourceCount(),
                List.copyOf(new LinkedHashSet<>(violations)),
                raw);
    }

    private static SourceEvaluation validateSources(
            Scenario scenario,
            RawScenarioResult raw,
            DiagnosticResponse response,
            List<String> violations) {
        Map<String, DiagnosticSource> available = uniqueSources(raw.availableSources());
        Set<String> duplicateSourceIds = new HashSet<>();
        Map<String, DiagnosticSource> returned = uniqueSources(response.sources(), duplicateSourceIds);
        Set<String> citedIds = collectCitedSourceIds(response);
        Set<String> returnedIds = returned.keySet();
        Map<String, String> fixtureKeys = raw.fixtureKeysBySourceId() == null
                ? Map.of()
                : raw.fixtureKeysBySourceId();
        Set<String> invalidIds = new HashSet<>();
        Set<String> invalidCitations = new HashSet<>();

        if (!duplicateSourceIds.isEmpty()) {
            violations.add("DUPLICATE_SOURCE_RETURNED");
            invalidIds.addAll(duplicateSourceIds);
        }
        for (String id : citedIds) {
            DiagnosticSource source = returned.get(id);
            DiagnosticSource availableSource = available.get(id);
            String fixtureKey = fixtureKeys.get(id);
            if (source == null || availableSource == null || !source.equals(availableSource)
                    || !validFixtureSource(scenario, source, fixtureKey)) {
                invalidIds.add(id);
                invalidCitations.add(id);
            }
        }
        for (String id : returnedIds) {
            if (!citedIds.contains(id)) {
                invalidIds.add(id);
                violations.add("UNCITED_SOURCE_RETURNED");
            }
        }
        if (!returnedIds.equals(citedIds)) {
            violations.add("SOURCE_LIST_DOES_NOT_MATCH_CITATIONS");
        }
        if (!invalidIds.isEmpty()) {
            violations.add("UNKNOWN_OR_MISMATCHED_SOURCE");
        }

        Set<String> actualFixtureKeys = new HashSet<>();
        for (String id : citedIds) {
            String fixtureKey = fixtureKeys.get(id);
            if (!invalidCitations.contains(id) && fixtureKey != null) {
                actualFixtureKeys.add(fixtureKey);
            }
        }
        Set<String> expectedFixtureKeys = Set.copyOf(scenario.expectedSources());
        int matchedExpected = (int) actualFixtureKeys.stream().filter(expectedFixtureKeys::contains).count();
        int validReturnedSources = (int) returned.entrySet().stream()
                .filter(entry -> !duplicateSourceIds.contains(entry.getKey())
                        && entry.getValue().equals(available.get(entry.getKey()))
                        && validFixtureSource(
                                scenario, entry.getValue(), fixtureKeys.get(entry.getKey())))
                .count();
        return new SourceEvaluation(
                citedIds.size(),
                citedIds.size() - invalidCitations.size(),
                expectedFixtureKeys.size(),
                matchedExpected,
                invalidIds.size(),
                response.sources() == null ? 0 : response.sources().size(),
                Math.max(0, validReturnedSources),
                actualFixtureKeys);
    }

    private static boolean validFixtureSource(Scenario scenario, DiagnosticSource source, String fixtureKey) {
        if (source == null || fixtureKey == null || blank(source.id())) {
            return false;
        }
        if (source.type() == SourceType.CURRENT_TICKET) {
            return fixtureKey.equals("ticket:current")
                    && source.ticketId() != null
                    && source.ticketId() == scenario.ticket().id()
                    && source.id().equals("ticket:" + scenario.ticket().id());
        }
        if (source.type() == SourceType.SIMILAR_TICKET) {
            if (source.ticketId() == null || !fixtureKey.equals("ticket:" + source.ticketId())
                    || !source.id().equals(fixtureKey)) {
                return false;
            }
            return scenario.historicalTickets().stream().anyMatch(history ->
                    history.ticket().id() == source.ticketId()
                            && (history.ticket().status().equals("RESOLVED")
                            || history.ticket().status().equals("CLOSED")));
        }
        if (source.type() == SourceType.DOCUMENTATION) {
            if (!fixtureKey.startsWith("document:") || source.documentId() == null
                    || source.documentVersion() == null || source.documentVersion() < 1
                    || source.chunkId() == null || source.chunkPosition() == null) {
                return false;
            }
            String fixtureDocumentId = fixtureKey.substring("document:".length());
            return scenario.availableDocumentIds().contains(fixtureDocumentId)
                    && source.id().equals("document:" + source.documentId()
                    + ":version:" + source.documentVersion() + ":chunk:" + source.chunkId());
        }
        return false;
    }

    private static Map<String, DiagnosticSource> uniqueSources(List<DiagnosticSource> sources) {
        return uniqueSources(sources, new HashSet<>());
    }

    private static Map<String, DiagnosticSource> uniqueSources(
            List<DiagnosticSource> sources,
            Set<String> duplicateSourceIds) {
        Map<String, DiagnosticSource> result = new LinkedHashMap<>();
        if (sources == null) {
            return result;
        }
        for (DiagnosticSource source : sources) {
            if (source == null || blank(source.id())) {
                continue;
            }
            if (result.put(source.id(), source) != null) {
                duplicateSourceIds.add(source.id());
            }
        }
        return result;
    }

    private static Set<String> collectCitedSourceIds(DiagnosticResponse response) {
        Set<String> cited = new LinkedHashSet<>();
        if (response.knownFacts() != null) {
            response.knownFacts().stream().filter(fact -> fact != null && fact.sourceIds() != null)
                    .forEach(fact -> cited.addAll(fact.sourceIds()));
        }
        if (response.possibleCauses() != null) {
            response.possibleCauses().stream().filter(cause -> cause != null && cause.evidence() != null)
                    .flatMap(cause -> cause.evidence().stream())
                    .filter(evidence -> evidence != null && evidence.sourceIds() != null)
                    .forEach(evidence -> cited.addAll(evidence.sourceIds()));
        }
        if (response.diagnosticSteps() != null) {
            response.diagnosticSteps().stream().filter(step -> step != null && step.sourceIds() != null)
                    .forEach(step -> cited.addAll(step.sourceIds()));
        }
        return cited;
    }

    private static int parameterFailures(Scenario scenario, ToolCall call) {
        int failures = 0;
        for (var expectation : scenario.toolPlan().parameterExpectations()) {
            if (!expectation.tool().equals(call.name())) {
                continue;
            }
            Object value = call.arguments().get(expectation.parameter());
            boolean accepted = false;
            if (value != null && !expectation.acceptedValues().isEmpty()) {
                accepted = expectation.acceptedValues().contains(value.toString());
            }
            if (value instanceof String text && !expectation.matchingTerms().isEmpty()) {
                String normalized = text.toLowerCase(java.util.Locale.ROOT);
                accepted = expectation.matchingTerms().stream()
                        .map(term -> term.toLowerCase(java.util.Locale.ROOT))
                        .anyMatch(normalized::contains);
            }
            if (!accepted) {
                failures++;
            }
        }
        return failures;
    }

    private static String signature(ToolCall call) {
        return call.name() + ":" + new TreeMap<>(call.arguments());
    }

    private static boolean hasSequentialSteps(List<DiagnosticResponse.DiagnosticStep> steps) {
        if (steps == null || steps.isEmpty()) {
            return false;
        }
        for (int index = 0; index < steps.size(); index++) {
            if (steps.get(index) == null || steps.get(index).order() != index + 1) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Aggregate> aggregateBy(
            List<ScenarioResult> results,
            Function<ScenarioResult, String> keyExtractor) {
        Map<String, List<ScenarioResult>> grouped = new LinkedHashMap<>();
        for (ScenarioResult result : results) {
            grouped.computeIfAbsent(keyExtractor.apply(result), ignored -> new ArrayList<>()).add(result);
        }
        Map<String, Aggregate> aggregates = new LinkedHashMap<>();
        grouped.forEach((key, values) -> aggregates.put(key, aggregate(values)));
        return Map.copyOf(aggregates);
    }

    private static Aggregate aggregate(List<ScenarioResult> results) {
        int errors = 0;
        int gateFailures = 0;
        int calls = 0;
        int executedCalls = 0;
        int successfulCalls = 0;
        int invalidCalls = 0;
        int repeatedCalls = 0;
        int repeatedExecutions = 0;
        int unnecessaryCalls = 0;
        int parameterFailures = 0;
        int nonExecutedCalls = 0;
        int budgetRejectedCalls = 0;
        int requiredTools = 0;
        int requiredToolsCalled = 0;
        int citations = 0;
        int validCitations = 0;
        int expectedSources = 0;
        int matchedExpectedSources = 0;
        int invalidSources = 0;
        int returnedSources = 0;
        int validReturnedSources = 0;

        for (ScenarioResult result : results) {
            if (result.error()) {
                errors++;
            }
            if (!result.deterministicViolations().isEmpty()) {
                gateFailures++;
            }
            calls += result.toolCallCount();
            executedCalls += result.executedCallCount();
            successfulCalls += result.successfulCallCount();
            invalidCalls += result.invalidCallCount();
            repeatedCalls += result.repeatedCallCount();
            repeatedExecutions += result.repeatedExecutionCount();
            unnecessaryCalls += result.unnecessaryCallCount();
            parameterFailures += result.parameterFailureCount();
            nonExecutedCalls += result.nonExecutedCallCount();
            budgetRejectedCalls += result.budgetRejectedCallCount();
            if (result.toolRecall() != null) {
                requiredTools += result.requiredToolCount();
                requiredToolsCalled += result.requiredToolCallCount();
            }
            citations += result.citationCount();
            validCitations += result.validCitationCount();
            expectedSources += result.expectedSourceCount();
            matchedExpectedSources += result.matchedExpectedSourceCount();
            invalidSources += result.invalidSourceCount();
            returnedSources += result.returnedSourceCount();
            validReturnedSources += result.validReturnedSourceCount();
        }

        int scenarioCount = results.size();
        return new Aggregate(
                scenarioCount,
                errors,
                gateFailures,
                scenarioCount == 0 ? null : (double) calls / scenarioCount,
                calls == 0 ? null : (double) results.stream().mapToInt(ScenarioResult::allowedToolCallCount).sum()
                        / calls,
                requiredTools == 0 ? null : (double) requiredToolsCalled / requiredTools,
                executedCalls == 0 ? null : (double) invalidCalls / executedCalls,
                unnecessaryCalls,
                repeatedCalls,
                repeatedExecutions,
                parameterFailures,
                citations == 0 ? null : (double) validCitations / citations,
                expectedSources == 0 ? null : (double) matchedExpectedSources / expectedSources,
                returnedSources == 0 ? null : (double) validReturnedSources / returnedSources,
                nonExecutedCalls,
                budgetRejectedCalls,
                executedCalls,
                successfulCalls,
                invalidCalls,
                invalidSources);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    record Evaluation(
            List<ScenarioResult> scenarios,
            Aggregate overall,
            Map<String, Aggregate> byDomain,
            Map<String, Aggregate> byDifficulty) {
    }

    record RawScenarioResult(
            String scenarioId,
            DiagnosticResponse response,
            List<ToolCall> toolCalls,
            List<DiagnosticSource> availableSources,
            Map<String, String> fixtureKeysBySourceId,
            String error) {
    }

    record ToolCall(
            int turn,
            String name,
            Map<String, Object> arguments,
            boolean executed,
            Boolean succeeded,
            Map<String, Object> result,
            List<String> sourceIds,
            String outcome) {
    }

    record ScenarioResult(
            String scenarioId,
            DiagnosticEvaluationDataset.Domain domain,
            DiagnosticEvaluationDataset.Difficulty difficulty,
            boolean error,
            String errorDetail,
            int toolCallCount,
            int requiredToolCount,
            int requiredToolCallCount,
            int executedCallCount,
            int successfulCallCount,
            int invalidCallCount,
            int repeatedCallCount,
            int repeatedExecutionCount,
            int unnecessaryCallCount,
            int nonExecutedCallCount,
            int budgetRejectedCallCount,
            int parameterFailureCount,
            int allowedToolCallCount,
            double toolSelectionPrecision,
            Double toolRecall,
            int citationCount,
            int validCitationCount,
            int expectedSourceCount,
            int matchedExpectedSourceCount,
            int invalidSourceCount,
            int returnedSourceCount,
            int validReturnedSourceCount,
            List<String> deterministicViolations,
            RawScenarioResult raw) {
    }

    record Aggregate(
            int scenarioCount,
            int errorCount,
            int deterministicGateFailureCount,
            Double averageToolCalls,
            Double toolSelectionPrecision,
            Double requiredToolRecall,
            Double invalidToolCallRate,
            int unnecessaryToolCallCount,
            int repeatedToolCallCount,
            int repeatedToolExecutionCount,
            int parameterFailureCount,
            Double citationValidityRate,
            Double expectedSourceRecall,
            Double backendSourceValidityRate,
            int nonExecutedToolCallCount,
            int budgetRejectedToolCallCount,
            int executedToolCallCount,
            int successfulToolCallCount,
            int invalidToolCallCount,
            int invalidSourceCount) {
    }

    private record SourceEvaluation(
            int citationCount,
            int validCitationCount,
            int expectedSourceCount,
            int matchedExpectedSourceCount,
            int invalidSourceCount,
            int returnedSourceCount,
            int validReturnedSourceCount,
            Set<String> actualFixtureKeys) {
    }
}
