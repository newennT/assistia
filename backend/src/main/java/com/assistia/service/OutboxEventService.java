package com.assistia.service;

import com.assistia.dto.OutboxWebhookEvent;
import com.assistia.dto.TicketCreatedEventData;
import com.assistia.entity.OutboxEvent;
import com.assistia.entity.Ticket;
import com.assistia.repository.OutboxEventJpaRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Service
public class OutboxEventService {
    private final OutboxEventJpaRepository events;
    private final ObjectMapper objectMapper;
    private final Clock clock = Clock.systemUTC();

    public OutboxEventService(OutboxEventJpaRepository events, ObjectMapper objectMapper) {
        this.events = events;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent recordTicketCreated(Ticket ticket) {
        UUID eventId = UUID.randomUUID();
        Instant occurredAt = clock.instant();
        OutboxWebhookEvent event = new OutboxWebhookEvent(
                eventId,
                "ticket.created",
                1,
                DateTimeFormatter.ISO_INSTANT.format(occurredAt),
                new TicketCreatedEventData(
                        ticket.getId(),
                        ticket.getCategory().name(),
                        ticket.getPriority().name(),
                        ticket.getStatus().name()));
        try {
            return events.saveAndFlush(new OutboxEvent(
                    eventId,
                    event.eventType(),
                    "ticket",
                    ticket.getId(),
                    objectMapper.writeValueAsString(event),
                    LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC)));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize the ticket-created outbox event.", exception);
        }
    }
}
