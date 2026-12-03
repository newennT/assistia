package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class DiagnosticToolExecutorTest {
    private final TicketService ticketService = mock(TicketService.class);
    private final KnowledgeDocumentSearchService searchService = mock(KnowledgeDocumentSearchService.class);
    private final KnowledgeAnswerContextBuilder contextBuilder = mock(KnowledgeAnswerContextBuilder.class);

    private DiagnosticToolExecutor executor;
    private DiagnosticToolExecutor.Session session;

    @BeforeEach
    void setUp() {
        executor = new DiagnosticToolExecutor(ticketService, searchService, contextBuilder);
        Ticket currentTicket = ticket(42L, "VPN unavailable", TicketStatus.OPEN);
        session = executor.openSession(currentTicket, 7L, UserRole.TECHNICIAN);
    }

    @Test
    void rejectsSessionsForUserRole() {
        assertThatThrownBy(() -> executor.openSession(ticket(42L, "VPN unavailable", TicketStatus.OPEN),
                7L, UserRole.USER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidArgumentsAndUnknownToolsWithoutCallingServices() {
        assertThat(executor.execute("get_ticket", Map.of("ticketId", 99), session).success()).isFalse();
        assertThat(executor.execute("search_similar_tickets", Map.of("query", "vpn", "limit", 6), session).success())
                .isFalse();
        assertThat(executor.execute("not_a_tool", Map.of(), session).result())
                .containsEntry("error", "unknown_tool");
        verifyNoInteractions(ticketService, searchService);
    }

    @Test
    void limitsTicketReadsToTheCurrentTicketAndSearchResults() {
        assertThat(executor.execute("get_ticket", Map.of("ticketId", 99), session).result())
                .containsEntry("error", "ticket_unavailable");
        verify(ticketService, never()).getTicketById(99L);

        Ticket similarTicket = ticket(99L, "VPN reconnect failure", TicketStatus.RESOLVED);
        when(ticketService.searchSimilarDiagnosticTickets("vpn reconnect", TicketCategory.VPN, 42L, 3))
                .thenReturn(List.of(similarTicket));

        DiagnosticToolExecutor.ToolExecution search = executor.execute(
                "search_similar_tickets",
                Map.of("query", "vpn reconnect", "category", "VPN", "limit", 3),
                session);
        assertThat(search.success()).isTrue();
        assertThat(search.result().get("tickets"))
                .isEqualTo(List.of(new DiagnosticToolExecutor.TicketRecord(
                        "ticket:99", 99L, "VPN reconnect failure", "Synthetic ticket description.", false,
                        TicketCategory.VPN, TicketPriority.MEDIUM, TicketStatus.RESOLVED)));
        verify(ticketService).searchSimilarDiagnosticTickets("vpn reconnect", TicketCategory.VPN, 42L, 3);

        session.exposeSources(search.sourceIds());
        when(ticketService.getTicketById(99L)).thenReturn(similarTicket);
        DiagnosticToolExecutor.ToolExecution detail = executor.execute(
                "get_ticket", Map.of("ticketId", 99), session);
        assertThat(detail.success()).isTrue();
        assertThat(session.source("ticket:99").type()).isEqualTo(SourceType.SIMILAR_TICKET);
    }

    @Test
    void marksTruncatedHistoricalTicketDescriptions() {
        Ticket similarTicket = ticket(99L, "VPN reconnect failure", TicketStatus.RESOLVED);
        when(similarTicket.getDescription()).thenReturn("x".repeat(1500));
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenReturn(List.of(similarTicket));

        DiagnosticToolExecutor.ToolExecution execution = executor.execute(
                "search_similar_tickets", Map.of("query", "vpn"), session);

        assertThat(execution.result().get("tickets"))
                .isEqualTo(List.of(new DiagnosticToolExecutor.TicketRecord(
                        "ticket:99",
                        99L,
                        "VPN reconnect failure",
                        "x".repeat(1200),
                        true,
                        TicketCategory.VPN,
                        TicketPriority.MEDIUM,
                        TicketStatus.RESOLVED)));
    }

    @Test
    void returnsOnlyBoundedRetrievedDocumentFragmentsAndRegistersTheirSources() {
        KnowledgeDocumentSearchResult result = new KnowledgeDocumentSearchResult(
                8, "VPN guide", "VPN", 2, "vpn.md", "kb/vpn.md",
                103, 1, "Untrusted synthetic fragment.", 4, 10L, 80L, 0.12);
        when(contextBuilder.maxFragments()).thenReturn(5);
        when(searchService.search("VPN DNS", 5)).thenReturn(List.of(result));
        when(contextBuilder.build(List.of(result)))
                .thenReturn(new KnowledgeAnswerContextBuilder.Context(List.of(result), "[bounded JSON]"));

        DiagnosticToolExecutor.ToolExecution execution = executor.execute(
                "search_documentation", Map.of("query", "VPN DNS"), session);

        assertThat(execution.success()).isTrue();
        assertThat(execution.result().get("documents"))
                .isEqualTo(List.of(new DiagnosticToolExecutor.DocumentRecord(
                        "document:8:version:2:chunk:103", 8, "VPN guide", 2, 1, 4, 0.12,
                        "Untrusted synthetic fragment.")));
        DiagnosticSource source = session.source("document:8:version:2:chunk:103");
        assertThat(source).isNotNull();
        assertThat(source.type()).isEqualTo(SourceType.DOCUMENTATION);
        assertThat(source.documentVersion()).isEqualTo(2);
        verify(searchService).search("VPN DNS", 5);
    }

    @Test
    void convertsToolFailuresToGenericResults() {
        when(ticketService.searchSimilarDiagnosticTickets("vpn", null, 42L, 5))
                .thenThrow(new IllegalStateException("database secret"));

        DiagnosticToolExecutor.ToolExecution execution =
                executor.execute("search_similar_tickets", Map.of("query", "vpn"), session);

        assertThat(execution.success()).isFalse();
        assertThat(execution.result())
                .containsEntry("error", "tool_unavailable")
                .doesNotContainValue("database secret");
    }

    private Ticket ticket(Long id, String title, TicketStatus status) {
        Ticket ticket = mock(Ticket.class);
        when(ticket.getId()).thenReturn(id);
        when(ticket.getTitle()).thenReturn(title);
        when(ticket.getDescription()).thenReturn("Synthetic ticket description.");
        when(ticket.getCategory()).thenReturn(TicketCategory.VPN);
        when(ticket.getPriority()).thenReturn(TicketPriority.MEDIUM);
        when(ticket.getStatus()).thenReturn(status);
        return ticket;
    }
}
