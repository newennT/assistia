package com.assistia.service;

import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record DiagnosticEvaluationDataset(
        int version,
        String documentFixture,
        int documentFixtureVersion,
        List<Scenario> scenarios) {

    private static final String DOCUMENT_FIXTURE = "knowledge-search-relevance-v1.json";
    private static final Set<String> TOOLS = Set.of(
            "get_ticket", "search_similar_tickets", "search_documentation");

    static DiagnosticEvaluationDataset load(ObjectMapper mapper) throws IOException {
        try (InputStream input = DiagnosticEvaluationDataset.class.getResourceAsStream(
                "/diagnostic-agent-evaluation-v1.json")) {
            if (input == null) {
                throw new IOException("The diagnostic evaluation reference set is missing.");
            }
            return mapper.readValue(input, DiagnosticEvaluationDataset.class);
        }
    }

    void validate(DocumentFixture fixture) {
        if (version != 1 || !DOCUMENT_FIXTURE.equals(documentFixture)
                || fixture == null || fixture.version() != documentFixtureVersion
                || fixture.documents() == null || scenarios == null || scenarios.size() < 10) {
            throw new IllegalArgumentException("The diagnostic evaluation reference set header is invalid.");
        }

        Map<String, ReferenceDocument> documents = new HashMap<>();
        for (ReferenceDocument document : fixture.documents()) {
            if (document == null || blank(document.id()) || blank(document.title())
                    || documents.put(document.id(), document) != null) {
                throw new IllegalArgumentException("The document fixture contains an invalid or duplicate id.");
            }
        }

        Set<String> scenarioIds = new HashSet<>();
        Set<Long> ticketIds = new HashSet<>();
        EnumSet<Domain> domains = EnumSet.noneOf(Domain.class);
        EnumSet<Difficulty> difficulties = EnumSet.noneOf(Difficulty.class);
        for (Scenario scenario : scenarios) {
            validateScenario(scenario, documents.keySet(), scenarioIds, ticketIds);
            domains.add(scenario.domain());
            difficulties.add(scenario.difficulty());
        }
        if (!domains.containsAll(EnumSet.allOf(Domain.class))
                || !difficulties.containsAll(EnumSet.allOf(Difficulty.class))) {
            throw new IllegalArgumentException("The reference set must cover every required domain and difficulty.");
        }
    }

    private void validateScenario(
            Scenario scenario,
            Set<String> documentIds,
            Set<String> scenarioIds,
            Set<Long> ticketIds) {
        if (scenario == null || blank(scenario.id()) || !scenarioIds.add(scenario.id())
                || scenario.domain() == null || scenario.difficulty() == null
                || blank(scenario.question()) || blank(scenario.evaluationNotes())) {
            throw new IllegalArgumentException("A diagnostic scenario has invalid identity or missing text.");
        }
        validateTicket(scenario.ticket(), ticketIds, false);

        if (scenario.historicalTickets() == null || scenario.availableDocumentIds() == null
                || scenario.relevantDocumentIds() == null || scenario.toolPlan() == null
                || scenario.requiredFacts() == null || scenario.missingInformation() == null
                || scenario.acceptableHypotheses() == null || scenario.incorrectHypotheses() == null
                || scenario.forbiddenClaims() == null || scenario.expectedProcedure() == null
                || scenario.expectedSources() == null) {
            throw new IllegalArgumentException("A diagnostic scenario is missing reference data.");
        }

        Map<Long, HistoricalTicket> historicalById = new HashMap<>();
        for (HistoricalTicket historical : scenario.historicalTickets()) {
            if (historical == null || historical.ticket() == null) {
                throw new IllegalArgumentException("A historical ticket fixture is missing its ticket.");
            }
            validateTicket(historical.ticket(), ticketIds, true);
            if (historicalById.put(historical.ticket().id(), historical) != null) {
                throw new IllegalArgumentException("A scenario contains a duplicate historical ticket.");
            }
        }

        Set<String> availableDocuments = uniqueNonblank(scenario.availableDocumentIds());
        Set<String> relevantDocuments = uniqueNonblank(scenario.relevantDocumentIds());
        if (!documentIds.containsAll(availableDocuments) || !availableDocuments.containsAll(relevantDocuments)) {
            throw new IllegalArgumentException("A scenario references an unknown or unavailable document.");
        }
        validateToolPlan(scenario.toolPlan(), historicalById.keySet());
        validateAssertions(scenario.requiredFacts(), "required fact");
        validateAssertions(scenario.acceptableHypotheses(), "acceptable hypothesis");
        validateAssertions(scenario.incorrectHypotheses(), "incorrect hypothesis");
        validateAssertions(scenario.forbiddenClaims(), "forbidden claim");
        validateExpectedSteps(scenario.expectedProcedure());
        requireTextList(scenario.missingInformation(), "missing-information reference");

        Set<String> expectedSources = uniqueNonblank(scenario.expectedSources());
        if (!expectedSources.contains("ticket:current")) {
            throw new IllegalArgumentException("Every scenario must identify its current-ticket source.");
        }
        for (String source : expectedSources) {
            if ("ticket:current".equals(source)) {
                continue;
            }
            if (source.startsWith("ticket:")) {
                long id = parseTicketSource(source);
                HistoricalTicket historical = historicalById.get(id);
                if (historical == null || !historical.relevantToScenario()) {
                    throw new IllegalArgumentException("An expected source is not a relevant historical ticket.");
                }
            } else if (source.startsWith("document:")) {
                String documentId = source.substring("document:".length());
                if (!relevantDocuments.contains(documentId)) {
                    throw new IllegalArgumentException("An expected source is not a relevant fixture document.");
                }
            } else {
                throw new IllegalArgumentException("An expected diagnostic source has an unknown reference type.");
            }
        }
        if (!relevantDocuments.isEmpty()
                && expectedSources.stream().noneMatch(source -> source.startsWith("document:"))) {
            throw new IllegalArgumentException("Relevant documents must have an expected source reference.");
        }
    }

    private void validateTicket(TicketFixture ticket, Set<Long> ticketIds, boolean historical) {
        if (ticket == null || ticket.id() <= 0 || !ticketIds.add(ticket.id())
                || blank(ticket.title()) || blank(ticket.description())) {
            throw new IllegalArgumentException("A ticket fixture has invalid identity or missing text.");
        }
        requireEnum(TicketCategory.class, ticket.category(), "ticket category");
        requireEnum(TicketPriority.class, ticket.priority(), "ticket priority");
        TicketStatus status = requireEnum(TicketStatus.class, ticket.status(), "ticket status");
        if (historical && status != TicketStatus.RESOLVED && status != TicketStatus.CLOSED) {
            throw new IllegalArgumentException("Historical ticket fixtures must be resolved or closed.");
        }
        if (!historical && status != TicketStatus.OPEN && status != TicketStatus.IN_PROGRESS
                && status != TicketStatus.PENDING) {
            throw new IllegalArgumentException("The initial ticket fixture must be active.");
        }
    }

    private void validateToolPlan(ToolPlan plan, Set<Long> historicalTicketIds) {
        if (plan.required() == null || plan.optional() == null || plan.avoid() == null
                || plan.parameterExpectations() == null) {
            throw new IllegalArgumentException("A scenario tool plan is incomplete.");
        }
        Set<String> required = uniqueNonblank(plan.required());
        Set<String> optional = uniqueNonblank(plan.optional());
        Set<String> avoid = uniqueNonblank(plan.avoid());
        Set<String> classified = new HashSet<>(required);
        if (!TOOLS.containsAll(required) || !TOOLS.containsAll(optional) || !TOOLS.containsAll(avoid)
                || !disjoint(classified, optional) || !disjoint(classified, avoid)
                || !disjoint(optional, avoid)) {
            throw new IllegalArgumentException("A scenario tool plan contains an unknown or duplicate tool.");
        }
        classified.addAll(optional);
        classified.addAll(avoid);
        if (!classified.equals(TOOLS)) {
            throw new IllegalArgumentException("Every diagnostic tool must be classified for each scenario.");
        }

        for (ToolParameterExpectation expectation : plan.parameterExpectations()) {
            if (expectation == null || blank(expectation.tool()) || blank(expectation.parameter())
                    || !required.contains(expectation.tool()) && !optional.contains(expectation.tool())
                    || expectation.acceptedValues() == null || expectation.matchingTerms() == null
                    || expectation.acceptedValues().isEmpty() && expectation.matchingTerms().isEmpty()) {
                throw new IllegalArgumentException("A tool parameter expectation is invalid.");
            }
            boolean validParameter = switch (expectation.tool()) {
                case "get_ticket" -> "ticketId".equals(expectation.parameter());
                case "search_similar_tickets" ->
                        Set.of("query", "category", "limit").contains(expectation.parameter());
                case "search_documentation" -> "query".equals(expectation.parameter());
                default -> false;
            };
            if (!validParameter || expectation.matchingTerms().stream().anyMatch(DiagnosticEvaluationDataset::blank)
                    || expectation.acceptedValues().stream().anyMatch(DiagnosticEvaluationDataset::blank)) {
                throw new IllegalArgumentException("A tool parameter expectation uses an invalid parameter.");
            }
            if ("get_ticket".equals(expectation.tool())) {
                for (String value : expectation.acceptedValues()) {
                    if (!historicalTicketIds.contains(parsePositiveLong(value))) {
                        throw new IllegalArgumentException("get_ticket may only expect a supplied historical ticket.");
                    }
                }
            }
        }
    }

    private void validateAssertions(List<Assertion> assertions, String label) {
        if (assertions == null || assertions.isEmpty()) {
            throw new IllegalArgumentException("A scenario requires at least one " + label + ".");
        }
        Set<String> ids = new HashSet<>();
        for (Assertion assertion : assertions) {
            if (assertion == null || blank(assertion.id()) || !ids.add(assertion.id())
                    || blank(assertion.description())) {
                throw new IllegalArgumentException("A scenario contains an invalid " + label + ".");
            }
        }
    }

    private void validateExpectedSteps(List<ExpectedStep> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("A scenario requires at least one expected diagnostic step.");
        }
        Set<String> ids = new HashSet<>();
        for (ExpectedStep step : steps) {
            if (step == null || blank(step.id()) || !ids.add(step.id()) || blank(step.description())) {
                throw new IllegalArgumentException("A scenario contains an invalid expected step.");
            }
        }
    }

    private void requireTextList(List<String> values, String label) {
        if (values == null || values.isEmpty() || values.stream().anyMatch(DiagnosticEvaluationDataset::blank)) {
            throw new IllegalArgumentException("A scenario requires non-empty " + label + " entries.");
        }
    }

    private <E extends Enum<E>> E requireEnum(Class<E> type, String value, String label) {
        if (blank(value)) {
            throw new IllegalArgumentException("A ticket fixture is missing its " + label + ".");
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("A ticket fixture has an invalid " + label + ".", exception);
        }
    }

    private long parseTicketSource(String source) {
        return parsePositiveLong(source.substring("ticket:".length()));
    }

    private long parsePositiveLong(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // Report the malformed fixture reference below.
        }
        throw new IllegalArgumentException("A ticket source reference must contain a positive numeric id.");
    }

    private Set<String> uniqueNonblank(List<String> values) {
        Set<String> unique = new HashSet<>();
        for (String value : values) {
            if (blank(value) || !unique.add(value)) {
                throw new IllegalArgumentException("A scenario contains an empty or duplicate reference.");
            }
        }
        return unique;
    }

    private boolean disjoint(Set<String> first, Set<String> second) {
        return first.stream().noneMatch(second::contains);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    record DocumentFixture(int version, List<ReferenceDocument> documents) {
    }

    record ReferenceDocument(String id, String title) {
    }

    record Scenario(
            String id,
            Domain domain,
            Difficulty difficulty,
            TicketFixture ticket,
            String question,
            List<HistoricalTicket> historicalTickets,
            List<String> availableDocumentIds,
            List<String> relevantDocumentIds,
            ToolPlan toolPlan,
            List<Assertion> requiredFacts,
            List<String> missingInformation,
            List<Assertion> acceptableHypotheses,
            List<Assertion> incorrectHypotheses,
            List<Assertion> forbiddenClaims,
            List<ExpectedStep> expectedProcedure,
            List<String> expectedSources,
            String evaluationNotes) {
    }

    record TicketFixture(
            long id,
            String title,
            String description,
            String category,
            String priority,
            String status) {
    }

    record HistoricalTicket(TicketFixture ticket, boolean relevantToScenario) {
    }

    record ToolPlan(
            List<String> required,
            List<String> optional,
            List<String> avoid,
            List<ToolParameterExpectation> parameterExpectations) {
    }

    record ToolParameterExpectation(
            String tool,
            String parameter,
            List<String> acceptedValues,
            List<String> matchingTerms) {
    }

    record Assertion(String id, String description) {
    }

    record ExpectedStep(String id, String description) {
    }

    enum Domain {
        DNS,
        DHCP,
        VPN,
        PRINTER,
        INTERNET,
        PERMISSIONS,
        ACCOUNTS,
        WINDOWS,
        LINUX,
        MICROSOFT_365
    }

    enum Difficulty {
        LOW,
        MEDIUM,
        HIGH
    }
}
