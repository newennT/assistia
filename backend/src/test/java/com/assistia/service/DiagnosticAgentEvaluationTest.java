package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.UserRole;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.Models;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@EnabledIfEnvironmentVariable(named = "ASSISTIA_GEMINI_DIAGNOSTIC_EVAL", matches = "true")
class DiagnosticAgentEvaluationTest {
    private static final int MAX_TOOL_CALLS = 3;
    private static final int MAX_TOOL_TURNS = 2;
    private static final int MAX_TOOL_RESULT_CHARACTERS = 24_000;
    private static final String DEFAULT_MODEL = "gemini-3.6-flash";

    @Test
    void evaluatesDiagnosticAgentAgainstSyntheticReferenceSet() throws Exception {
        String apiKey = System.getenv("GEMINI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("GEMINI_API_KEY is required for live diagnostic evaluation.");
        }

        ObjectMapper mapper = new ObjectMapper();
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        DiagnosticEvaluationDataset dataset = DiagnosticEvaluationDataset.load(mapper);
        KnowledgeRagEvaluationDataset.DocumentFixture documentFixture = loadDocumentFixture(mapper);
        dataset.validate(new DiagnosticEvaluationDataset.DocumentFixture(
                documentFixture.version(),
                documentFixture.documents().stream()
                        .map(document -> new DiagnosticEvaluationDataset.ReferenceDocument(
                                document.id(), document.title()))
                        .toList()));

        String model = resolveEvaluationModel(
                System.getenv("ASSISTIA_GEMINI_MODEL"),
                System.getenv("GEMINI_MODEL"));
        Client client = Client.builder()
                .apiKey(apiKey)
                .httpOptions(HttpOptions.builder().apiVersion("v1beta").timeout(20_000).build())
                .build();
        try {
            EvaluationRun run = runEvaluation(
                    client.models, mapper, validator, dataset, documentFixture, model);
            DiagnosticEvaluationMetrics.Evaluation evaluation = DiagnosticEvaluationMetrics.evaluate(
                    dataset.scenarios(), run.rawResults(), validator, MAX_TOOL_CALLS, MAX_TOOL_TURNS);
            List<String> scenarioIds = dataset.scenarios().stream()
                    .map(DiagnosticEvaluationDataset.Scenario::id)
                    .toList();
            DiagnosticEvaluationReport baseline = readBaseline(dataset, documentFixture.version(), mapper);
            String runId = UUID.randomUUID().toString();
            Path reportPath = reportPath(runId);
            String configuredBaseline = System.getenv("ASSISTIA_DIAGNOSTIC_EVALUATION_BASELINE");
            if (configuredBaseline != null && !configuredBaseline.isBlank()
                    && reportPath.toAbsolutePath().normalize()
                    .equals(Path.of(configuredBaseline).toAbsolutePath().normalize())) {
                throw new IllegalArgumentException("The evaluation report must not overwrite its baseline.");
            }
            DiagnosticEvaluationReport report = new DiagnosticEvaluationReport(
                    runId,
                    Instant.now().toString(),
                    dataset.version(),
                    documentFixture.version(),
                    model,
                    evaluation.scenarios().size(),
                    DiagnosticEvaluationReport.status(evaluation.overall()),
                    evaluation.overall(),
                    evaluation.byDomain(),
                    evaluation.byDifficulty(),
                    evaluation.scenarios(),
                    DiagnosticEvaluationComparison.compare(
                            baseline,
                            dataset.version(),
                            documentFixture.version(),
                            scenarioIds,
                            evaluation.overall(),
                            evaluation.byDomain(),
                            evaluation.byDifficulty()));
            writeReport(reportPath, mapper, report);
            System.out.printf(
                    "Diagnostic evaluation run=%s status=%s dataset=v%d model=%s scenarios=%d "
                            + "toolPrecision=%s requiredToolRecall=%s citationValidity=%s report=%s%n",
                    report.runId(),
                    report.status(),
                    report.referenceSetVersion(),
                    report.generationModel(),
                    report.scenarioCount(),
                    report.overall().toolSelectionPrecision(),
                    report.overall().requiredToolRecall(),
                    report.overall().citationValidityRate(),
                    reportPath.toAbsolutePath());
            for (var entry : report.byDomain().entrySet()) {
                System.out.printf(
                        "Diagnostic evaluation domain=%s precision=%s recall=%s errors=%d gateFailures=%d%n",
                        entry.getKey(),
                        entry.getValue().toolSelectionPrecision(),
                        entry.getValue().requiredToolRecall(),
                        entry.getValue().errorCount(),
                        entry.getValue().deterministicGateFailureCount());
            }
        } finally {
            client.close();
        }
    }

    private EvaluationRun runEvaluation(
            Models realModels,
            ObjectMapper mapper,
            Validator validator,
            DiagnosticEvaluationDataset dataset,
            KnowledgeRagEvaluationDataset.DocumentFixture documentFixture,
            String model) {
        Models models = spy(realModels);
        TicketService ticketService = mock(TicketService.class);
        KnowledgeDocumentSearchService documentSearchService = mock(KnowledgeDocumentSearchService.class);
        KnowledgeAnswerContextBuilder contextBuilder = new KnowledgeAnswerContextBuilder(mapper, 5, 12_000);
        DiagnosticToolExecutor tools = spy(new DiagnosticToolExecutor(
                ticketService, documentSearchService, contextBuilder));
        ObjectProvider<DiagnosticGenerationProvider> providerProvider = mock(ObjectProvider.class);
        AtomicReference<DiagnosticCapture> currentCapture = new AtomicReference<>();
        AtomicReference<DiagnosticToolExecutor.Session> currentSession = new AtomicReference<>();
        AtomicReference<DiagnosticEvaluationDataset.Scenario> currentScenario = new AtomicReference<>();
        Map<Long, Ticket> ticketFixtures = createTicketFixtures(dataset);
        Map<String, KnowledgeRagEvaluationDataset.ReferenceDocument> documentsByFixtureId = new HashMap<>();
        Map<String, Long> documentIdsByFixtureId = new HashMap<>();
        Map<Long, String> documentFixtureIdsById = new HashMap<>();
        for (int index = 0; index < documentFixture.documents().size(); index++) {
            KnowledgeRagEvaluationDataset.ReferenceDocument document = documentFixture.documents().get(index);
            long documentId = 20_000L + index;
            documentsByFixtureId.put(document.id(), document);
            documentIdsByFixtureId.put(document.id(), documentId);
            documentFixtureIdsById.put(documentId, document.id());
        }

        when(ticketService.getTicketById(anyLong())).thenAnswer(invocation -> {
            Ticket ticket = ticketFixtures.get(invocation.getArgument(0));
            if (ticket == null) {
                throw new IllegalStateException("The synthetic ticket fixture is unavailable.");
            }
            return ticket;
        });
        when(ticketService.searchSimilarDiagnosticTickets(
                anyString(), nullable(TicketCategory.class), anyLong(), anyInt()))
                .thenAnswer(invocation -> {
                    DiagnosticEvaluationDataset.Scenario scenario = currentScenario.get();
                    return scenario.historicalTickets().stream()
                            .filter(DiagnosticEvaluationDataset.HistoricalTicket::relevantToScenario)
                            .map(history -> ticketFixtures.get(history.ticket().id()))
                            .toList();
                });
        when(documentSearchService.search(anyString(), anyInt())).thenAnswer(invocation -> {
            DiagnosticEvaluationDataset.Scenario scenario = currentScenario.get();
            return scenario.relevantDocumentIds().stream()
                    .map(documentsByFixtureId::get)
                    .map(document -> new KnowledgeDocumentSearchResult(
                            documentIdsByFixtureId.get(document.id()),
                            document.title(),
                            document.category(),
                            1,
                            document.id() + ".md",
                            "synthetic/" + document.id(),
                            documentIdsByFixtureId.get(document.id()) + 50_000L,
                            0,
                            document.content(),
                            null,
                            null,
                            null,
                            0.1))
                    .toList();
        });

        doAnswer(invocation -> {
            DiagnosticToolExecutor.Session session =
                    (DiagnosticToolExecutor.Session) invocation.callRealMethod();
            currentSession.set(session);
            return session;
        }).when(tools).openSession(any(Ticket.class), anyLong(), any(UserRole.class));
        doAnswer(invocation -> {
            DiagnosticToolExecutor.ToolExecution execution =
                    (DiagnosticToolExecutor.ToolExecution) invocation.callRealMethod();
            DiagnosticCapture capture = currentCapture.get();
            if (capture != null) {
                capture.recordExecution(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        execution);
            }
            return execution;
        }).when(tools).execute(anyString(), any(), any());

        doAnswer(invocation -> {
            GenerateContentResponse response = (GenerateContentResponse) invocation.callRealMethod();
            DiagnosticCapture capture = currentCapture.get();
            if (capture != null) {
                capture.recordModelTurn(response.functionCalls());
            }
            return response;
        }).when(models).generateContent(anyString(), anyList(), any(GenerateContentConfig.class));

        GeminiDiagnosticGenerationProvider generationProvider = new GeminiDiagnosticGenerationProvider(
                models,
                mapper,
                validator,
                tools,
                model,
                MAX_TOOL_CALLS,
                MAX_TOOL_TURNS,
                MAX_TOOL_RESULT_CHARACTERS,
                20_000);
        when(providerProvider.getIfAvailable()).thenReturn(generationProvider);
        DiagnosticOrchestrationService orchestration = new DiagnosticOrchestrationService(
                ticketService, tools, providerProvider, validator, 90_000);

        List<DiagnosticEvaluationMetrics.RawScenarioResult> rawResults = new ArrayList<>();
        for (DiagnosticEvaluationDataset.Scenario scenario : dataset.scenarios()) {
            currentScenario.set(scenario);
            currentSession.set(null);
            DiagnosticCapture capture = new DiagnosticCapture();
            currentCapture.set(capture);
            DiagnosticResponse response = null;
            String error = null;
            try {
                response = orchestration.diagnose(
                        scenario.ticket().id(),
                        scenario.question(),
                        1L,
                        UserRole.TECHNICIAN);
            } catch (ResponseStatusException exception) {
                error = Integer.toString(exception.getStatusCode().value());
            } catch (RuntimeException exception) {
                error = exception.getClass().getSimpleName();
            }
            DiagnosticToolExecutor.Session session = currentSession.get();
            List<DiagnosticSource> availableSources =
                    session == null ? List.of() : session.exposedSources();
            Map<String, String> fixtureKeys = fixtureKeys(
                    availableSources, documentFixtureIdsById);
            rawResults.add(new DiagnosticEvaluationMetrics.RawScenarioResult(
                    scenario.id(),
                    response,
                    capture.toolCalls(),
                    availableSources,
                    fixtureKeys,
                    error));
        }
        return new EvaluationRun(List.copyOf(rawResults));
    }

    private Map<Long, Ticket> createTicketFixtures(DiagnosticEvaluationDataset dataset) {
        Map<Long, Ticket> tickets = new HashMap<>();
        for (DiagnosticEvaluationDataset.Scenario scenario : dataset.scenarios()) {
            addTicket(tickets, scenario.ticket());
            scenario.historicalTickets().forEach(history -> addTicket(tickets, history.ticket()));
        }
        return Map.copyOf(tickets);
    }

    private void addTicket(
            Map<Long, Ticket> tickets,
            DiagnosticEvaluationDataset.TicketFixture fixture) {
        Ticket ticket = mock(Ticket.class);
        when(ticket.getId()).thenReturn(fixture.id());
        when(ticket.getTitle()).thenReturn(fixture.title());
        when(ticket.getDescription()).thenReturn(fixture.description());
        when(ticket.getCategory()).thenReturn(TicketCategory.valueOf(fixture.category()));
        when(ticket.getPriority()).thenReturn(TicketPriority.valueOf(fixture.priority()));
        when(ticket.getStatus()).thenReturn(TicketStatus.valueOf(fixture.status()));
        tickets.put(fixture.id(), ticket);
    }

    private Map<String, String> fixtureKeys(
            List<DiagnosticSource> sources,
            Map<Long, String> documentFixtureIdsById) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (DiagnosticSource source : sources) {
            switch (source.type()) {
                case CURRENT_TICKET -> keys.put(source.id(), "ticket:current");
                case SIMILAR_TICKET -> keys.put(source.id(), "ticket:" + source.ticketId());
                case DOCUMENTATION -> {
                    String fixtureId = documentFixtureIdsById.get(source.documentId());
                    if (fixtureId != null) {
                        keys.put(source.id(), "document:" + fixtureId);
                    }
                }
            }
        }
        return Map.copyOf(keys);
    }

    private KnowledgeRagEvaluationDataset.DocumentFixture loadDocumentFixture(ObjectMapper mapper)
            throws IOException {
        try (InputStream input = getClass().getResourceAsStream("/knowledge-search-relevance-v1.json")) {
            if (input == null) {
                throw new IOException("The synthetic diagnostic document fixture is missing.");
            }
            return mapper.readValue(input, KnowledgeRagEvaluationDataset.DocumentFixture.class);
        }
    }

    private Path reportPath(String runId) {
        String configuredPath = System.getenv("ASSISTIA_DIAGNOSTIC_EVALUATION_REPORT");
        return configuredPath == null || configuredPath.isBlank()
                ? Path.of("target", "diagnostic-evaluation", "diagnostic-evaluation-" + runId + ".json")
                : Path.of(configuredPath);
    }

    private DiagnosticEvaluationReport readBaseline(
            DiagnosticEvaluationDataset dataset,
            int documentFixtureVersion,
            ObjectMapper mapper) throws IOException {
        String configuredPath = System.getenv("ASSISTIA_DIAGNOSTIC_EVALUATION_BASELINE");
        if (configuredPath == null || configuredPath.isBlank()) {
            return null;
        }
        DiagnosticEvaluationReport baseline =
                mapper.readValue(Path.of(configuredPath).toFile(), DiagnosticEvaluationReport.class);
        if (baseline == null || baseline.runId() == null || baseline.runId().isBlank()
                || baseline.overall() == null || baseline.byDomain() == null || baseline.byDifficulty() == null
                || baseline.scenarios() == null) {
            throw new IllegalArgumentException("The diagnostic baseline report is incomplete.");
        }
        List<String> expectedScenarioIds = dataset.scenarios().stream()
                .map(DiagnosticEvaluationDataset.Scenario::id)
                .toList();
        List<String> baselineScenarioIds = baseline.scenarios().stream()
                .map(DiagnosticEvaluationMetrics.ScenarioResult::scenarioId)
                .toList();
        if (baseline.referenceSetVersion() != dataset.version()
                || baseline.documentFixtureVersion() != documentFixtureVersion
                || !expectedScenarioIds.equals(baselineScenarioIds)) {
            throw new IllegalArgumentException("The diagnostic baseline uses a different reference set.");
        }
        return baseline;
    }

    private void writeReport(
            Path path,
            ObjectMapper mapper,
            DiagnosticEvaluationReport report) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                path,
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                StandardCharsets.UTF_8);
    }

    static String resolveEvaluationModel(String explicitOverride, String applicationModel) {
        if (explicitOverride != null && !explicitOverride.isBlank()) {
            return explicitOverride.trim();
        }
        if (applicationModel != null && !applicationModel.isBlank()) {
            return applicationModel.trim();
        }
        return DEFAULT_MODEL;
    }

    private record EvaluationRun(List<DiagnosticEvaluationMetrics.RawScenarioResult> rawResults) {
    }

    private static final class DiagnosticCapture {
        private final List<PendingToolCall> pendingCalls = new ArrayList<>();
        private final AtomicInteger turn = new AtomicInteger();

        void recordModelTurn(List<FunctionCall> functionCalls) {
            int currentTurn = turn.incrementAndGet();
            if (functionCalls == null) {
                return;
            }
            for (FunctionCall call : functionCalls) {
                pendingCalls.add(new PendingToolCall(
                        currentTurn,
                        call.name().orElse(""),
                        call.args().orElse(Map.of())));
            }
        }

        void recordExecution(
                String name,
                Map<String, Object> arguments,
                DiagnosticToolExecutor.ToolExecution execution) {
            pendingCalls.stream()
                    .filter(call -> !call.completed
                            && call.name.equals(name)
                            && call.arguments.equals(arguments))
                    .findFirst()
                    .ifPresent(call -> {
                        call.completed = true;
                        call.executed = true;
                        call.succeeded = execution.success();
                        call.result = execution.result();
                        call.sourceIds = execution.sourceIds();
                        call.outcome = execution.success() ? "success" : "tool_rejected";
                    });
        }

        List<DiagnosticEvaluationMetrics.ToolCall> toolCalls() {
            int callsAcceptedByProvider = 0;
            Set<String> signatures = new HashSet<>();
            List<DiagnosticEvaluationMetrics.ToolCall> results = new ArrayList<>();
            for (PendingToolCall call : pendingCalls) {
                String outcome = call.outcome;
                if (!call.completed) {
                    if (call.turn > MAX_TOOL_TURNS) {
                        outcome = "turn_budget_exhausted";
                    } else if (callsAcceptedByProvider >= MAX_TOOL_CALLS) {
                        outcome = "call_budget_exhausted";
                    } else {
                        callsAcceptedByProvider++;
                        if (!signatures.add(signature(call))) {
                            outcome = "duplicate_call";
                        } else {
                            outcome = "provider_rejected";
                        }
                    }
                } else {
                    callsAcceptedByProvider++;
                    signatures.add(signature(call));
                }
                results.add(new DiagnosticEvaluationMetrics.ToolCall(
                            call.turn,
                            call.name,
                            call.arguments,
                            call.executed,
                            call.succeeded,
                            call.result,
                            call.sourceIds,
                            outcome));
            }
            return List.copyOf(results);
        }

        private String signature(PendingToolCall call) {
            return call.name + ":" + new TreeMap<>(call.arguments);
        }
    }

    private static final class PendingToolCall {
        private final int turn;
        private final String name;
        private final Map<String, Object> arguments;
        private boolean completed;
        private boolean executed;
        private Boolean succeeded;
        private Map<String, Object> result = Map.of();
        private List<String> sourceIds = List.of();
        private String outcome;

        private PendingToolCall(int turn, String name, Map<String, Object> arguments) {
            this.turn = turn;
            this.name = name;
            this.arguments = Map.copyOf(arguments);
        }
    }
}
