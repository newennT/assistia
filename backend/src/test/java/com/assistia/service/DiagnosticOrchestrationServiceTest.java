package com.assistia.service;

import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.UserRole;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import jakarta.validation.Validation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiagnosticOrchestrationServiceTest {
    private final TicketService ticketService = mock(TicketService.class);
    private final KnowledgeDocumentSearchService searchService = mock(KnowledgeDocumentSearchService.class);
    private final KnowledgeAnswerContextBuilder contextBuilder = mock(KnowledgeAnswerContextBuilder.class);
    private final ObjectProvider<DiagnosticGenerationProvider> providerProvider = mock(ObjectProvider.class);
    private final DiagnosticGenerationProvider generationProvider = mock(DiagnosticGenerationProvider.class);

    private DiagnosticOrchestrationService service;
    private Ticket ticket;

    @BeforeEach
    void setUp() {
        ticket = mock(Ticket.class);
        when(ticket.getId()).thenReturn(42L);
        when(ticket.getTitle()).thenReturn("VPN unavailable");
        when(ticket.getDescription()).thenReturn("VPN connection fails.");
        when(ticket.getCategory()).thenReturn(TicketCategory.VPN);
        when(ticket.getStatus()).thenReturn(TicketStatus.OPEN);
        when(ticketService.getTicketById(42L)).thenReturn(ticket);
        when(providerProvider.getIfAvailable()).thenReturn(generationProvider);
        service = service(90_000);
    }

    @Test
    void returnsStructuredDiagnosticAndReconstructsOnlyCitedBackendSources() {
        when(generationProvider.generate(anyString(), any(), any(), any()))
                .thenAnswer(invocation -> response(
                        invocation.<DiagnosticToolExecutor.Session>getArgument(2).initialTicket().sourceId(), 1));

        var result = service.diagnose(42L, "VPN issue", 7L, UserRole.TECHNICIAN);

        assertThat(result.ticketId()).isEqualTo(42L);
        assertThat(result.category()).isEqualTo(TicketCategory.VPN);
        assertThat(result.technicalChecksPerformed()).isFalse();
        assertThat(result.notPerformed()).isNotEmpty();
        assertThat(result.sources()).extracting(DiagnosticSource::id).containsExactly("ticket:42");
        verify(generationProvider).generate(eq("VPN issue"), any(), any(), any());
    }

    @Test
    void rejectsAnySourceReferenceNotExposedByABackendTool() {
        when(generationProvider.generate(anyString(), any(), any(), any()))
                .thenReturn(response("ticket:999", 1));

        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.ADMIN))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void rejectsNonSequentialDiagnosticSteps() {
        when(generationProvider.generate(anyString(), any(), any(), any()))
                .thenReturn(response("ticket:42", 2));

        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.TECHNICIAN))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void deniesUserBeforeLoadingATicketOrCallingTheModel() {
        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.USER))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(ticketService, generationProvider);
    }

    @Test
    void rejectsInvalidQuestionAndMissingGenerationProvider() {
        assertThatThrownBy(() -> service.diagnose(42L, "x".repeat(2001), 7L, UserRole.TECHNICIAN))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        when(providerProvider.getIfAvailable()).thenReturn(null);
        service = service(90_000);
        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.TECHNICIAN))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void rejectsOversizedCurrentTicketBeforeCallingTheModel() {
        when(ticket.getDescription()).thenReturn("x".repeat(12_001));

        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.TECHNICIAN))
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                                .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        verifyNoInteractions(generationProvider);
    }

    @Test
    void mapsExpiredDiagnosticDeadlineToGatewayTimeout() {
        when(generationProvider.generate(anyString(), any(), any(), any()))
                .thenThrow(new DiagnosticDeadlineExceededException());

        assertThatThrownBy(() -> service.diagnose(42L, null, 7L, UserRole.TECHNICIAN))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
    }

    private DiagnosticOrchestrationService service(long timeoutMillis) {
        return new DiagnosticOrchestrationService(
                ticketService,
                new DiagnosticToolExecutor(ticketService, searchService, contextBuilder),
                providerProvider,
                Validation.buildDefaultValidatorFactory().getValidator(),
                timeoutMillis);
    }

    private GeneratedDiagnostic response(String sourceId, int stepOrder) {
        return new GeneratedDiagnostic(
                "VPN connection fails.",
                List.of(new GeneratedDiagnostic.Fact("VPN connection fails.", List.of(sourceId))),
                List.of(),
                List.of(new GeneratedDiagnostic.DiagnosticStep(
                        stepOrder,
                        "Collect the exact error",
                        "Obtain the complete VPN error.",
                        "The exact error is recorded.",
                        "The error helps select a safe next step.",
                        "Share the result with the technician.",
                        List.of(sourceId))),
                List.of("Exact VPN error"),
                List.of());
    }
}
