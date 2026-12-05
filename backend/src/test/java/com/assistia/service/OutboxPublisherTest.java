package com.assistia.service;

import com.assistia.repository.OutboxEventClaimRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.POST;

class OutboxPublisherTest {
    private static final String WEBHOOK_URL = "http://n8n.test/webhook/assistia";
    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final String TIMESTAMP = "1765000000";
    private static final String EXPECTED_SIGNATURE =
            "v1=584579ebb96d86d59b2a1c0311978bbaf312d526c26fe0050cb91337c4d266b4";
    private static final byte[] BODY = """
            {"eventId":"c9db8d73-8163-4f20-86d5-3ef189e8a7a5","eventType":"ticket.created","eventVersion":1}
            """.trim().getBytes(StandardCharsets.UTF_8);
    private static final UUID EVENT_ID = UUID.fromString("c9db8d73-8163-4f20-86d5-3ef189e8a7a5");
    private static final UUID CLAIM_TOKEN = UUID.fromString("57283f3c-d010-49ab-b623-650b99b77339");

    private OutboxEventClaimRepository events;
    private OutboxProperties properties;
    private OutboxHmacSigner signer;
    private MockRestServiceServer server;
    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        events = mock(OutboxEventClaimRepository.class);
        properties = new OutboxProperties();
        properties.setWebhookUrl(WEBHOOK_URL);
        properties.setHmacSecret(SECRET);
        signer = new OutboxHmacSigner();
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        publisher = new OutboxPublisher(
                events,
                builder.build(),
                properties,
                signer,
                Clock.fixed(Instant.ofEpochSecond(Long.parseLong(TIMESTAMP)), ZoneOffset.UTC));
    }

    @Test
    void sendsSignedEventAndMarksItPublishedOnAnySuccessfulStatus() {
        ClaimedOutboxEvent event = event(1);
        when(events.claimBatch(1, 10, 120)).thenReturn(List.of(event), List.of());
        server.expect(requestTo(WEBHOOK_URL))
                .andExpect(method(POST))
                .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andExpect(header(OutboxHmacSigner.TIMESTAMP_HEADER, TIMESTAMP))
                .andExpect(header(OutboxHmacSigner.SIGNATURE_HEADER, EXPECTED_SIGNATURE))
                .andExpect(content().bytes(BODY))
                .andRespond(withSuccess());

        publisher.publishBatch();

        server.verify();
        verify(events).markPublished(EVENT_ID, CLAIM_TOKEN);
    }

    @Test
    void retriesAnHttpFailureWithBackoff() {
        ClaimedOutboxEvent event = event(1);
        when(events.claimBatch(1, 10, 120)).thenReturn(List.of(event), List.of());
        server.expect(requestTo(WEBHOOK_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        publisher.publishBatch();

        server.verify();
        verify(events).markFailed(EVENT_ID, CLAIM_TOKEN, 1, 10, 5, "HTTP 503");
    }

    @Test
    void marksTheEventFailedAfterTheConfiguredMaximumAttempts() {
        ClaimedOutboxEvent event = event(10);
        when(events.claimBatch(1, 10, 120)).thenReturn(List.of(event), List.of());
        server.expect(requestTo(WEBHOOK_URL))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        publisher.publishBatch();

        server.verify();
        verify(events).markFailed(EVENT_ID, CLAIM_TOKEN, 10, 10, 0, "HTTP 502");
    }

    @Test
    void retriesNetworkTimeoutsWithoutPersistingResponseDetails() throws Exception {
        ClaimedOutboxEvent event = event(1);
        when(events.claimBatch(1, 10, 120)).thenReturn(List.of(event), List.of());
        server.expect(requestTo(WEBHOOK_URL))
                .andRespond(request -> {
                    throw new IOException("simulated timeout");
                });

        publisher.publishBatch();

        server.verify();
        verify(events).markFailed(
                eq(EVENT_ID),
                eq(CLAIM_TOKEN),
                eq(1),
                eq(10),
                eq(5),
                eq("Network error: ResourceAccessException"));
    }

    @Test
    void signsTheTimestampAndExactBodyBytesWithHmacSha256() {
        String signature = signer.sign(TIMESTAMP, BODY, SECRET);

        assertThat(HexFormat.of().parseHex(signature.substring(3))).hasSize(32);
        assertThat(signature).isEqualTo(EXPECTED_SIGNATURE);
        assertThat(new String(BODY, StandardCharsets.UTF_8)).doesNotContain(SECRET);
    }

    private ClaimedOutboxEvent event(int attempts) {
        return new ClaimedOutboxEvent(EVENT_ID, new String(BODY, StandardCharsets.UTF_8), attempts, CLAIM_TOKEN);
    }
}
