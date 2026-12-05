package com.assistia.dto;

import java.util.UUID;

public record OutboxWebhookEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        String occurredAt,
        TicketCreatedEventData data) {
}
