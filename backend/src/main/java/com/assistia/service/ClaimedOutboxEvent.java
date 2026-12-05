package com.assistia.service;

import java.util.UUID;

public record ClaimedOutboxEvent(
        UUID id,
        String payload,
        int attempts,
        UUID claimToken) {
}
