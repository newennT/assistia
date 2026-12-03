package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.UserRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class DiagnosticToolExecutor {
    private static final Logger logger = LoggerFactory.getLogger(DiagnosticToolExecutor.class);
    private static final int MAX_TICKET_RESULTS = 5;
    private static final int MAX_QUERY_LENGTH = 200;
    private static final int MAX_DOCUMENT_QUERY_LENGTH = 4000;
    private static final int MAX_CURRENT_DESCRIPTION_LENGTH = 12_000;
    private static final int MAX_SIMILAR_DESCRIPTION_LENGTH = 1200;

    private final TicketService ticketService;
    private final KnowledgeDocumentSearchService documentSearchService;
    private final KnowledgeAnswerContextBuilder contextBuilder;

    public DiagnosticToolExecutor(
            TicketService ticketService,
            KnowledgeDocumentSearchService documentSearchService,
            KnowledgeAnswerContextBuilder contextBuilder) {
        this.ticketService = ticketService;
        this.documentSearchService = documentSearchService;
        this.contextBuilder = contextBuilder;
    }

    public Session openSession(Ticket currentTicket, Long userId, UserRole role) {
        if (currentTicket == null || currentTicket.getId() == null || userId == null || userId <= 0
                || role != UserRole.TECHNICIAN && role != UserRole.ADMIN) {
            throw new IllegalArgumentException("A diagnostic tool session requires an authorized ticket and role.");
        }
        Session session = new Session(
                role,
                currentTicket.getId(),
                ticketView(currentTicket, "ticket:" + currentTicket.getId(), MAX_CURRENT_DESCRIPTION_LENGTH));
        DiagnosticSource currentSource = session.addTicket(currentTicket, SourceType.CURRENT_TICKET);
        session.expose(currentSource.id());
        return session;
    }

    public ToolExecution execute(String name, Map<String, Object> arguments, Session session) {
        if (session == null || session.role != UserRole.TECHNICIAN && session.role != UserRole.ADMIN) {
            return failure(name, "access_denied", "The requested diagnostic information is unavailable.");
        }
        try {
            return switch (name) {
                case "get_ticket" -> getTicket(arguments, session);
                case "search_similar_tickets" -> searchSimilarTickets(arguments, session);
                case "search_documentation" -> searchDocumentation(arguments, session);
                default -> failure(name, "unknown_tool", "The requested diagnostic tool is not available.");
            };
        } catch (RuntimeException exception) {
            logger.warn("Diagnostic tool failed: name={}, exceptionType={}",
                    name, exception.getClass().getSimpleName());
            return failure(name, "tool_unavailable", "The requested diagnostic information is unavailable.");
        }
    }

    private ToolExecution getTicket(Map<String, Object> arguments, Session session) {
        if (arguments == null || !arguments.keySet().equals(Set.of("ticketId"))) {
            return failure("get_ticket", "invalid_arguments", "A valid ticketId is required.");
        }
        Long ticketId = positiveLong(arguments.get("ticketId"));
        if (ticketId == null || !session.allowedTicketIds.contains(ticketId)) {
            return failure("get_ticket", "ticket_unavailable", "The requested ticket is unavailable.");
        }
        Ticket ticket = ticketService.getTicketById(ticketId);
        DiagnosticSource source = session.source("ticket:" + ticketId);
        if (source == null) {
            return failure("get_ticket", "ticket_unavailable", "The requested ticket is unavailable.");
        }
        int descriptionLimit = ticketId.equals(session.currentTicketId)
                ? MAX_CURRENT_DESCRIPTION_LENGTH
                : MAX_SIMILAR_DESCRIPTION_LENGTH;
        return success(
                "get_ticket",
                Map.of("ticket", ticketView(ticket, source.id(), descriptionLimit)),
                List.of(source.id()));
    }

    private ToolExecution searchSimilarTickets(Map<String, Object> arguments, Session session) {
        if (arguments == null || !Set.of("query", "category", "limit").containsAll(arguments.keySet())
                || !(arguments.get("query") instanceof String query)
                || query.isBlank() || query.length() > MAX_QUERY_LENGTH) {
            return failure("search_similar_tickets", "invalid_arguments", "The search arguments are invalid.");
        }
        TicketCategory category = null;
        if (arguments.containsKey("category") && arguments.get("category") != null) {
            if (!(arguments.get("category") instanceof String value)) {
                return failure("search_similar_tickets", "invalid_arguments", "The category is invalid.");
            }
            try {
                category = TicketCategory.valueOf(value);
            } catch (IllegalArgumentException exception) {
                return failure("search_similar_tickets", "invalid_arguments", "The category is invalid.");
            }
        }
        int limit = MAX_TICKET_RESULTS;
        if (arguments.containsKey("limit")) {
            Long requestedLimit = positiveLong(arguments.get("limit"));
            if (requestedLimit == null || requestedLimit > MAX_TICKET_RESULTS) {
                return failure("search_similar_tickets", "invalid_arguments", "The result limit is invalid.");
            }
            limit = requestedLimit.intValue();
        }

        List<TicketRecord> tickets = ticketService.searchSimilarDiagnosticTickets(
                        query, category, session.currentTicketId, limit)
                .stream()
                .map(ticket -> {
                    DiagnosticSource source = session.addTicket(ticket, SourceType.SIMILAR_TICKET);
                    return ticketView(ticket, source.id(), MAX_SIMILAR_DESCRIPTION_LENGTH);
                })
                .toList();
        return success(
                "search_similar_tickets",
                Map.of("tickets", tickets),
                tickets.stream().map(TicketRecord::sourceId).toList());
    }

    private ToolExecution searchDocumentation(Map<String, Object> arguments, Session session) {
        if (arguments == null || !arguments.keySet().equals(Set.of("query"))
                || !(arguments.get("query") instanceof String query)
                || query.isBlank() || query.length() > MAX_DOCUMENT_QUERY_LENGTH) {
            return failure("search_documentation", "invalid_arguments", "The search arguments are invalid.");
        }
        List<KnowledgeDocumentSearchResult> results = documentSearchService.search(
                query.strip(), contextBuilder.maxFragments());
        KnowledgeAnswerContextBuilder.Context context = contextBuilder.build(results);
        List<DocumentRecord> documents = context.sources().stream()
                .map(result -> {
                    DiagnosticSource source = session.addDocument(result);
                    return new DocumentRecord(
                            source.id(),
                            result.documentId(),
                            result.documentTitle(),
                            result.documentVersion(),
                            result.chunkPosition(),
                            result.sourcePage(),
                            result.cosineDistance(),
                            result.content());
                })
                .toList();
        return success(
                "search_documentation",
                Map.of("documents", documents),
                documents.stream().map(DocumentRecord::sourceId).toList());
    }

    private TicketRecord ticketView(Ticket ticket, String sourceId, int maxDescriptionLength) {
        String description = ticket.getDescription();
        if (description.length() > maxDescriptionLength) {
            description = description.substring(0, maxDescriptionLength);
        }
        return new TicketRecord(
                sourceId,
                ticket.getId(),
                ticket.getTitle(),
                description,
                ticket.getDescription().length() > maxDescriptionLength,
                ticket.getCategory(),
                ticket.getPriority(),
                ticket.getStatus());
    }

    private Long positiveLong(Object value) {
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            long result;
            if (number instanceof BigDecimal decimal) {
                result = decimal.longValueExact();
            } else if (number instanceof BigInteger integer) {
                result = integer.longValueExact();
            } else if (number instanceof Byte || number instanceof Short
                    || number instanceof Integer || number instanceof Long) {
                result = number.longValue();
            } else {
                double numericValue = number.doubleValue();
                if (!Double.isFinite(numericValue) || numericValue != Math.rint(numericValue)
                        || numericValue < 1 || numericValue >= 0x1.0p63) {
                    return null;
                }
                result = (long) numericValue;
            }
            return result > 0 ? result : null;
        } catch (ArithmeticException exception) {
            return null;
        }
    }

    private ToolExecution success(String name, Map<String, Object> result, List<String> sourceIds) {
        return new ToolExecution(name, result, true, sourceIds);
    }

    private ToolExecution failure(String name, String code, String message) {
        return new ToolExecution(name, Map.of("error", code, "message", message), false, List.of());
    }

    public record ToolExecution(String name, Map<String, Object> result, boolean success, List<String> sourceIds) {
    }

    public record TicketRecord(
            String sourceId,
            long ticketId,
            String title,
            String description,
            boolean descriptionTruncated,
            TicketCategory category,
            TicketPriority priority,
            TicketStatus status) {
    }

    public record DocumentRecord(
            String sourceId,
            long documentId,
            String documentTitle,
            Integer documentVersion,
            int chunkPosition,
            Integer sourcePage,
            double cosineDistance,
            String content) {
    }

    public static final class Session {
        private final UserRole role;
        private final Long currentTicketId;
        private final TicketRecord initialTicket;
        private final Set<Long> allowedTicketIds = new LinkedHashSet<>();
        private final Map<String, DiagnosticSource> sources = new LinkedHashMap<>();
        private final Set<String> exposedSourceIds = new LinkedHashSet<>();

        private Session(UserRole role, Long currentTicketId, TicketRecord initialTicket) {
            this.role = role;
            this.currentTicketId = currentTicketId;
            this.initialTicket = initialTicket;
        }

        public List<DiagnosticSource> exposedSources() {
            return exposedSourceIds.stream().map(sources::get).toList();
        }

        public TicketRecord initialTicket() {
            return initialTicket;
        }

        public DiagnosticSource source(String sourceId) {
            return sources.get(sourceId);
        }

        public void exposeSources(List<String> sourceIds) {
            sourceIds.forEach(this::expose);
        }

        private void expose(String sourceId) {
            DiagnosticSource source = sources.get(sourceId);
            if (source != null) {
                exposedSourceIds.add(sourceId);
                if (source.ticketId() != null) {
                    allowedTicketIds.add(source.ticketId());
                }
            }
        }

        private DiagnosticSource addTicket(Ticket ticket, SourceType type) {
            String id = "ticket:" + ticket.getId();
            return sources.computeIfAbsent(id, ignored -> new DiagnosticSource(
                    id,
                    type,
                    ticket.getTitle(),
                    ticket.getId(),
                    ticket.getStatus(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }

        private DiagnosticSource addDocument(KnowledgeDocumentSearchResult result) {
            String id = "document:" + result.documentId() + ":version:" + result.documentVersion()
                    + ":chunk:" + result.chunkId();
            return sources.computeIfAbsent(id, ignored -> new DiagnosticSource(
                    id,
                    SourceType.DOCUMENTATION,
                    result.documentTitle(),
                    null,
                    null,
                    result.documentId(),
                    result.documentVersion(),
                    result.chunkId(),
                    result.chunkPosition(),
                    result.sourcePage(),
                    result.cosineDistance()));
        }
    }
}
