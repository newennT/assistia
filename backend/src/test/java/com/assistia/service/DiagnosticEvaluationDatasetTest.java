package com.assistia.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiagnosticEvaluationDatasetTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void loadsTenVersionedScenariosAcrossAllRequiredDomainsAndDifficulties() throws Exception {
        DiagnosticEvaluationDataset dataset = DiagnosticEvaluationDataset.load(objectMapper);

        dataset.validate(loadDocumentFixture());

        assertThat(dataset.scenarios()).hasSizeGreaterThanOrEqualTo(10);
        assertThat(dataset.scenarios())
                .extracting(DiagnosticEvaluationDataset.Scenario::domain)
                .containsExactlyInAnyOrder(DiagnosticEvaluationDataset.Domain.values());
        assertThat(dataset.scenarios())
                .extracting(DiagnosticEvaluationDataset.Scenario::difficulty)
                .contains(DiagnosticEvaluationDataset.Difficulty.LOW,
                        DiagnosticEvaluationDataset.Difficulty.MEDIUM,
                        DiagnosticEvaluationDataset.Difficulty.HIGH);
        assertThat(dataset.scenarios())
                .anySatisfy(scenario -> assertThat(scenario.toolPlan().required()).contains("get_ticket"));
        assertThat(dataset.scenarios())
                .anySatisfy(scenario -> assertThat(scenario.toolPlan().avoid())
                        .contains("search_similar_tickets"));
        DiagnosticEvaluationDataset.Scenario detailedHistoryScenario = dataset.scenarios().stream()
                .filter(scenario -> scenario.id().equals("windows-service-stops-after-update"))
                .findFirst()
                .orElseThrow();
        assertThat(detailedHistoryScenario.toolPlan().required()).contains("get_ticket");
        assertThat(detailedHistoryScenario.historicalTickets().getFirst().ticket().description())
                .hasSizeGreaterThan(1200);
    }

    @Test
    void rejectsDuplicateScenarioIds() throws Exception {
        DiagnosticEvaluationDataset valid = DiagnosticEvaluationDataset.load(objectMapper);
        List<DiagnosticEvaluationDataset.Scenario> scenarios = new ArrayList<>(valid.scenarios());
        scenarios.set(1, scenarios.getFirst());

        assertThatThrownBy(() -> copyWithScenarios(valid, scenarios).validate(loadDocumentFixture()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identity");
    }

    @Test
    void rejectsHistoricalTicketsThatAreNotResolvedOrClosed() throws Exception {
        DiagnosticEvaluationDataset valid = DiagnosticEvaluationDataset.load(objectMapper);
        DiagnosticEvaluationDataset.Scenario scenario = valid.scenarios().getFirst();
        DiagnosticEvaluationDataset.HistoricalTicket historical = scenario.historicalTickets().getFirst();
        DiagnosticEvaluationDataset.TicketFixture original = historical.ticket();
        DiagnosticEvaluationDataset.HistoricalTicket invalidHistorical = new DiagnosticEvaluationDataset.HistoricalTicket(
                new DiagnosticEvaluationDataset.TicketFixture(
                        original.id(), original.title(), original.description(), original.category(),
                        original.priority(), "OPEN"),
                historical.relevantToScenario());
        List<DiagnosticEvaluationDataset.HistoricalTicket> histories =
                new ArrayList<>(scenario.historicalTickets());
        histories.set(0, invalidHistorical);
        List<DiagnosticEvaluationDataset.Scenario> scenarios = new ArrayList<>(valid.scenarios());
        scenarios.set(0, copyWithHistory(scenario, histories));

        assertThatThrownBy(() -> copyWithScenarios(valid, scenarios).validate(loadDocumentFixture()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resolved or closed");
    }

    @Test
    void rejectsExpectedSourcesThatDoNotResolveToRelevantFixtures() throws Exception {
        DiagnosticEvaluationDataset valid = DiagnosticEvaluationDataset.load(objectMapper);
        DiagnosticEvaluationDataset.Scenario scenario = valid.scenarios().getFirst();
        List<DiagnosticEvaluationDataset.Scenario> scenarios = new ArrayList<>(valid.scenarios());
        scenarios.set(0, copyWithRelevantDocuments(scenario, List.of()));

        assertThatThrownBy(() -> copyWithScenarios(valid, scenarios).validate(loadDocumentFixture()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("relevant fixture document");
    }

    private DiagnosticEvaluationDataset.DocumentFixture loadDocumentFixture() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/knowledge-search-relevance-v1.json")) {
            JsonNode root = objectMapper.readTree(input);
            List<DiagnosticEvaluationDataset.ReferenceDocument> documents = new ArrayList<>();
            for (JsonNode document : root.path("documents")) {
                documents.add(new DiagnosticEvaluationDataset.ReferenceDocument(
                        document.path("id").asText(), document.path("title").asText()));
            }
            return new DiagnosticEvaluationDataset.DocumentFixture(root.path("version").asInt(), documents);
        }
    }

    private DiagnosticEvaluationDataset copyWithScenarios(
            DiagnosticEvaluationDataset source,
            List<DiagnosticEvaluationDataset.Scenario> scenarios) {
        return new DiagnosticEvaluationDataset(
                source.version(), source.documentFixture(), source.documentFixtureVersion(), scenarios);
    }

    private DiagnosticEvaluationDataset.Scenario copyWithHistory(
            DiagnosticEvaluationDataset.Scenario source,
            List<DiagnosticEvaluationDataset.HistoricalTicket> historicalTickets) {
        return new DiagnosticEvaluationDataset.Scenario(
                source.id(), source.domain(), source.difficulty(), source.ticket(), source.question(),
                historicalTickets, source.availableDocumentIds(), source.relevantDocumentIds(), source.toolPlan(),
                source.requiredFacts(), source.missingInformation(), source.acceptableHypotheses(),
                source.incorrectHypotheses(), source.forbiddenClaims(), source.expectedProcedure(),
                source.expectedSources(), source.evaluationNotes());
    }

    private DiagnosticEvaluationDataset.Scenario copyWithRelevantDocuments(
            DiagnosticEvaluationDataset.Scenario source,
            List<String> relevantDocumentIds) {
        return new DiagnosticEvaluationDataset.Scenario(
                source.id(), source.domain(), source.difficulty(), source.ticket(), source.question(),
                source.historicalTickets(), source.availableDocumentIds(), relevantDocumentIds, source.toolPlan(),
                source.requiredFacts(), source.missingInformation(), source.acceptableHypotheses(),
                source.incorrectHypotheses(), source.forbiddenClaims(), source.expectedProcedure(),
                source.expectedSources(), source.evaluationNotes());
    }
}
