package com.assistia.service;

import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.UserRole;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Models;
import com.google.genai.types.Candidate;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;
import jakarta.validation.Validation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GeminiDiagnosticGenerationProviderTest {
    private Models models;
    private TicketService ticketService;
    private KnowledgeDocumentSearchService searchService;
    private KnowledgeAnswerContextBuilder contextBuilder;
    private DiagnosticToolExecutor toolExecutor;
    private DiagnosticToolExecutor.Session session;
    private GeminiDiagnosticGenerationProvider provider;

    @BeforeEach
    void setUp() {
        models = mock(Models.class);
        ticketService = mock(TicketService.class);
        searchService = mock(KnowledgeDocumentSearchService.class);
        contextBuilder = mock(KnowledgeAnswerContextBuilder.class);
        toolExecutor = new DiagnosticToolExecutor(ticketService, searchService, contextBuilder);
        session = toolExecutor.openSession(ticket(42L, "VPN down"), 7L, UserRole.TECHNICIAN);
        provider = provider(3, 2, 24_000);
    }

    @Test
    void parsesAValidStructuredAnswerWithoutToolCalls() {
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseText(validResponse("ticket:42")));

        GeneratedDiagnostic result = provider.generate(
                "Aide au diagnostic", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60)));

        assertThat(result.summary()).isEqualTo("VPN connection fails.");
        assertThat(session.exposedSources()).extracting(DiagnosticSource::id).containsExactly("ticket:42");
        verifyNoInteractions(ticketService, searchService);
    }

    @Test
    void executesAllowlistedToolsAndExposesOnlyReturnedSources() {
        Ticket similarTicket = ticket(99L, "VPN issue resolved");
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenReturn(List.of(similarTicket));
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "vpn"))))
                .thenReturn(responseText(validResponse("ticket:99")));

        GeneratedDiagnostic result = provider.generate(
                "Find relevant history", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60)));

        assertThat(result.knownFacts().getFirst().sourceIds()).containsExactly("ticket:99");
        assertThat(session.exposedSources()).extracting(DiagnosticSource::id)
                .containsExactly("ticket:42", "ticket:99");
        verify(ticketService).searchSimilarDiagnosticTickets("vpn", null, 42L, 5);
        verify(models, times(2)).generateContent(anyString(), anyList(), any());
    }

    @Test
    void countsRepeatedCallsAgainstTheBudgetWithoutExecutingThemAgain() {
        Ticket similarTicket = ticket(99L, "VPN issue resolved");
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenReturn(List.of(similarTicket));
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "vpn"))))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "vpn"))))
                .thenReturn(responseText(validResponse("ticket:99")));

        GeneratedDiagnostic result = provider(3, 2, 24_000).generate(
                "Find relevant history", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60)));

        assertThat(result.summary()).isEqualTo("VPN connection fails.");
        verify(ticketService, times(1)).searchSimilarDiagnosticTickets("vpn", null, 42L, 5);
        verify(models, times(3)).generateContent(anyString(), anyList(), any());
    }

    @Test
    void stopsWhenTheToolTurnBudgetIsExceeded() {
        Ticket similarTicket = ticket(99L, "VPN issue resolved");
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenReturn(List.of(similarTicket));
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "vpn"))))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "wifi"))));

        assertThatThrownBy(() -> provider(3, 1, 24_000).generate(
                "Find relevant history", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60))))
                .isInstanceOf(InvalidGeminiResponseException.class);
        verify(ticketService, times(1)).searchSimilarDiagnosticTickets("vpn", null, 42L, 5);
        verify(models, times(2)).generateContent(anyString(), anyList(), any());
    }

    @Test
    void rejectsExpiredDeadlinesBeforeCallingGemini() {
        assertThatThrownBy(() -> provider.generate(
                "Aide au diagnostic", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofNanos(1))))
                .isInstanceOf(DiagnosticDeadlineExceededException.class);
        verifyNoInteractions(models);
    }

    @Test
    void rejectsInvalidStructuredOutput() {
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseText("{not-json"));

        assertThatThrownBy(() -> provider.generate(
                "Aide au diagnostic", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60))))
                .isInstanceOf(InvalidGeminiResponseException.class);
    }

    @Test
    void wrapsGeminiFailuresWithoutExposingProviderDetails() {
        when(models.generateContent(anyString(), anyList(), any()))
                .thenThrow(new IllegalStateException("secret provider detail"));

        assertThatThrownBy(() -> provider.generate(
                "Aide au diagnostic", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60))))
                .isInstanceOf(GeminiProviderException.class)
                .hasMessage("Gemini request failed.")
                .hasMessageNotContaining("secret provider detail");
    }

    @Test
    void rejectsUndeclaredToolsWithoutExecutingThem() {
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseCalls(call("delete_ticket", Map.of("ticketId", 42))))
                .thenReturn(responseText(validResponse("ticket:42")));

        GeneratedDiagnostic result = provider.generate(
                "Aide au diagnostic", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60)));

        assertThat(result.summary()).isEqualTo("VPN connection fails.");
        verifyNoInteractions(ticketService, searchService);
        assertThat(session.exposedSources()).extracting(DiagnosticSource::id).containsExactly("ticket:42");
    }

    @Test
    void doesNotExposeSourcesFromAToolResultThatExceedsTheCumulativeSizeBudget() {
        Ticket oversizedTicket = ticket(99L, "VPN issue resolved");
        when(oversizedTicket.getDescription()).thenReturn("x".repeat(1500));
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenReturn(List.of(oversizedTicket));
        when(models.generateContent(anyString(), anyList(), any()))
                .thenReturn(responseCalls(call("search_similar_tickets", Map.of("query", "vpn"))))
                .thenReturn(responseText(validResponse("ticket:42")));

        provider(3, 2, 1000).generate(
                "Find relevant history", session.initialTicket(), session, new DiagnosticDeadline(Duration.ofSeconds(60)));

        assertThat(session.exposedSources()).extracting(DiagnosticSource::id).containsExactly("ticket:42");
    }

    private GeminiDiagnosticGenerationProvider provider(int maxCalls, int maxTurns, int maxResultCharacters) {
        return new GeminiDiagnosticGenerationProvider(
                models,
                new ObjectMapper(),
                Validation.buildDefaultValidatorFactory().getValidator(),
                toolExecutor,
                "test-model",
                maxCalls,
                maxTurns,
                maxResultCharacters,
                20_000);
    }

    private Ticket ticket(Long id, String title) {
        Ticket ticket = mock(Ticket.class);
        when(ticket.getId()).thenReturn(id);
        when(ticket.getTitle()).thenReturn(title);
        when(ticket.getDescription()).thenReturn("VPN connection fails.");
        when(ticket.getCategory()).thenReturn(TicketCategory.VPN);
        when(ticket.getPriority()).thenReturn(com.assistia.entity.TicketPriority.MEDIUM);
        when(ticket.getStatus()).thenReturn(TicketStatus.RESOLVED);
        return ticket;
    }

    private String validResponse(String sourceId) {
        return """
                {
                  "summary": "VPN connection fails.",
                  "knownFacts": [
                    {"statement": "The VPN connection fails.", "sourceIds": ["%s"]}
                  ],
                  "possibleCauses": [],
                  "diagnosticSteps": [{
                    "order": 1,
                    "title": "Collect the error",
                    "objective": "Obtain the exact VPN error.",
                    "expectedResult": "The complete error text is recorded.",
                    "interpretation": "The text can narrow the next diagnostic step.",
                    "nextAction": "Share the error with the technician.",
                    "sourceIds": ["%s"]
                  }],
                  "missingInformation": ["Exact error message"],
                  "limitations": []
                }
                """.formatted(sourceId, sourceId);
    }

    private FunctionCall call(String name, Map<String, Object> arguments) {
        return FunctionCall.builder().name(name).args(arguments).build();
    }

    private GenerateContentResponse responseText(String text) {
        return GenerateContentResponse.builder()
                .candidates(Candidate.builder().content(Content.fromParts(Part.fromText(text))).build())
                .build();
    }

    private GenerateContentResponse responseCalls(FunctionCall... calls) {
        Part[] parts = java.util.Arrays.stream(calls)
                .map(call -> Part.fromFunctionCall(call.name().orElseThrow(), call.args().orElseThrow()))
                .toArray(Part[]::new);
        return GenerateContentResponse.builder()
                .candidates(Candidate.builder().content(Content.builder().role("model").parts(parts).build()).build())
                .build();
    }
}
