package com.assistia.service;

import com.assistia.repository.OutboxEventClaimRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

public class OutboxPublisher {
    private static final Logger logger = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int MAX_BACKOFF_SECONDS = 3_600;

    private final OutboxEventClaimRepository events;
    private final RestClient restClient;
    private final OutboxProperties properties;
    private final OutboxHmacSigner signer;
    private final Clock clock;

    public OutboxPublisher(
            OutboxEventClaimRepository events,
            RestClient restClient,
            OutboxProperties properties,
            OutboxHmacSigner signer) {
        this(events, restClient, properties, signer, Clock.systemUTC());
    }

    OutboxPublisher(
            OutboxEventClaimRepository events,
            RestClient restClient,
            OutboxProperties properties,
            OutboxHmacSigner signer,
            Clock clock) {
        this.events = events;
        this.restClient = restClient;
        this.properties = properties;
        this.signer = signer;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${assistia.outbox.poll-interval-ms:1000}")
    public void publishBatch() {
        for (int index = 0; index < properties.getBatchSize(); index++) {
            var claimed = events.claimBatch(1, properties.getMaxAttempts(), properties.getReservationSeconds());
            if (claimed.isEmpty()) {
                return;
            }
            deliver(claimed.getFirst());
        }
    }

    private void deliver(ClaimedOutboxEvent event) {
        byte[] body = event.payload().getBytes(StandardCharsets.UTF_8);
        String timestamp = Long.toString(clock.instant().getEpochSecond());
        String signature = signer.sign(timestamp, body, properties.getHmacSecret());
        try {
            int status = restClient.post()
                    .uri(properties.getWebhookUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(OutboxHmacSigner.TIMESTAMP_HEADER, timestamp)
                    .header(OutboxHmacSigner.SIGNATURE_HEADER, signature)
                    .body(body)
                    .exchange((request, response) -> response.getStatusCode().value());
            if (status >= 200 && status < 300) {
                if (!events.markPublished(event.id(), event.claimToken())) {
                    logger.warn("Outbox event delivery completed after its reservation was lost: eventId={}",
                            event.id());
                }
                return;
            }
            recordFailure(event, "HTTP " + status);
        } catch (RestClientException exception) {
            recordFailure(event, "Network error: " + exception.getClass().getSimpleName());
        }
    }

    private void recordFailure(ClaimedOutboxEvent event, String error) {
        boolean failedPermanently = event.attempts() >= properties.getMaxAttempts();
        int delaySeconds = failedPermanently ? 0 : retryDelaySeconds(event.attempts());
        boolean updated = events.markFailed(
                event.id(),
                event.claimToken(),
                event.attempts(),
                properties.getMaxAttempts(),
                delaySeconds,
                error);
        if (updated) {
            logger.warn("Outbox event delivery failed: eventId={}, attempt={}, terminal={}, error={}",
                    event.id(), event.attempts(), failedPermanently, error);
        } else {
            logger.warn("Outbox event failure arrived after its reservation was lost: eventId={}", event.id());
        }
    }

    private int retryDelaySeconds(int attempts) {
        int exponent = Math.min(Math.max(attempts - 1, 0), 10);
        return Math.min(MAX_BACKOFF_SECONDS, 5 << exponent);
    }
}
