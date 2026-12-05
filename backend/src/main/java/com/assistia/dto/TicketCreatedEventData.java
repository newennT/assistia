package com.assistia.dto;

public record TicketCreatedEventData(
        Long ticketId,
        String category,
        String priority,
        String status) {
}
