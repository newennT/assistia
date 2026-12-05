package com.assistia.repository;

import com.assistia.service.ClaimedOutboxEvent;
import com.assistia.support.SqlServerTestDatabaseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in test for SQL Server row-claiming semantics; never targets a developer database. */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_SQLSERVER_V6_TESTS", matches = "true")
class OutboxEventClaimSqlServerTest {
    private static final String PAYLOAD = """
            {"eventId":"00000000-0000-0000-0000-000000000001","eventType":"ticket.created"}
            """;

    @Autowired
    private OutboxEventClaimRepository claims;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void protectTestDatabase(DynamicPropertyRegistry registry) {
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @BeforeEach
    void clearOutbox() {
        jdbc.update("DELETE FROM dbo.outbox_events");
    }

    @Test
    void concurrentWorkersCannotClaimTheSameEvent() throws Exception {
        UUID eventId = insertPendingEvent();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> claimAfter(start));
            var second = executor.submit(() -> claimAfter(start));
            start.countDown();
            List<ClaimedOutboxEvent> claimed = List.of(
                    first.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS)).stream()
                    .flatMap(List::stream)
                    .toList();

            assertThat(claimed).hasSize(1);
            assertThat(claimed.getFirst().id()).isEqualTo(eventId);
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM dbo.outbox_events WHERE id=? AND status='PROCESSING'",
                Integer.class,
                eventId)).isEqualTo(1);
    }

    @Test
    void expiredReservationIsReclaimedAndFinalExpiredAttemptBecomesFailed() {
        UUID eventId = insertProcessingEvent(1);

        List<ClaimedOutboxEvent> reclaimed = claims.claimBatch(1, 2, 120);

        assertThat(reclaimed).singleElement().satisfies(event -> {
            assertThat(event.id()).isEqualTo(eventId);
            assertThat(event.attempts()).isEqualTo(2);
        });
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM dbo.outbox_events WHERE id=? AND status='PROCESSING'",
                Integer.class,
                eventId)).isEqualTo(1);

        jdbc.update("""
                UPDATE dbo.outbox_events
                SET attempts=2, locked_until=DATEADD(SECOND, -10, SYSUTCDATETIME())
                WHERE id=?
                """, eventId);
        assertThat(claims.claimBatch(1, 2, 120)).isEmpty();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM dbo.outbox_events WHERE id=?",
                String.class,
                eventId)).isEqualTo("FAILED");
    }

    @Test
    void recordsRetryAndPublishedTransitionsOnlyForTheCurrentClaim() {
        UUID eventId = insertPendingEvent();
        ClaimedOutboxEvent firstClaim = claims.claimBatch(1, 2, 120).getFirst();

        assertThat(claims.markFailed(
                eventId, firstClaim.claimToken(), firstClaim.attempts(), 2, 0, "HTTP 503")).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM dbo.outbox_events WHERE id=?",
                String.class,
                eventId)).isEqualTo("PENDING");

        ClaimedOutboxEvent retryClaim = claims.claimBatch(1, 2, 120).getFirst();
        assertThat(claims.markPublished(eventId, firstClaim.claimToken())).isFalse();
        assertThat(claims.markFailed(
                eventId, firstClaim.claimToken(), firstClaim.attempts(), 2, 0, "stale worker")).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM dbo.outbox_events WHERE id=?",
                String.class,
                eventId)).isEqualTo("PROCESSING");
        assertThat(jdbc.queryForObject(
                "SELECT CONVERT(varchar(36), claim_token) FROM dbo.outbox_events WHERE id=?",
                String.class,
                eventId)).isEqualTo(retryClaim.claimToken().toString());

        assertThat(claims.markPublished(eventId, retryClaim.claimToken())).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM dbo.outbox_events WHERE id=?",
                String.class,
                eventId)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject(
                "SELECT published_at FROM dbo.outbox_events WHERE id=?",
                java.time.LocalDateTime.class,
                eventId)).isNotNull();
    }

    private List<ClaimedOutboxEvent> claimAfter(CountDownLatch start) throws InterruptedException {
        start.await();
        return claims.claimBatch(1, 5, 120);
    }

    private UUID insertPendingEvent() {
        UUID eventId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO dbo.outbox_events
                    (id, event_type, aggregate_type, aggregate_id, payload, status, attempts,
                     created_at, next_attempt_at)
                VALUES (?, 'ticket.created', 'ticket', 123, ?, 'PENDING', 0,
                        SYSUTCDATETIME(), SYSUTCDATETIME())
                """, eventId, PAYLOAD);
        return eventId;
    }

    private UUID insertProcessingEvent(int attempts) {
        UUID eventId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO dbo.outbox_events
                    (id, event_type, aggregate_type, aggregate_id, payload, status, attempts,
                     created_at, next_attempt_at, locked_until, claim_token)
                VALUES (?, 'ticket.created', 'ticket', 123, ?, 'PROCESSING', ?,
                        SYSUTCDATETIME(), SYSUTCDATETIME(),
                        DATEADD(SECOND, -10, SYSUTCDATETIME()), NEWID())
                """, eventId, PAYLOAD, attempts);
        return eventId;
    }
}
