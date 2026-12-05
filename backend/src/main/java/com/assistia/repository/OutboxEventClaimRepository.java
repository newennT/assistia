package com.assistia.repository;

import com.assistia.service.ClaimedOutboxEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxEventClaimRepository {
    private static final String CLAIM_SQL = """
            ;WITH eligible AS (
                SELECT TOP (?) event.id
                FROM dbo.outbox_events AS event WITH (UPDLOCK, READPAST, ROWLOCK, READCOMMITTEDLOCK)
                WHERE (
                    event.status = 'PENDING'
                    AND event.next_attempt_at <= SYSUTCDATETIME()
                    AND event.attempts < ?
                ) OR (
                    event.status = 'PROCESSING'
                    AND event.locked_until <= SYSUTCDATETIME()
                    AND event.attempts < ?
                )
                ORDER BY CASE
                    WHEN event.status = 'PENDING' THEN event.next_attempt_at
                    ELSE event.locked_until
                END, event.created_at, event.id
            )
            UPDATE event
            SET status = 'PROCESSING',
                attempts = event.attempts + 1,
                locked_until = DATEADD(SECOND, ?, SYSUTCDATETIME()),
                claim_token = NEWID()
            OUTPUT inserted.id, inserted.payload, inserted.attempts, inserted.claim_token
            FROM dbo.outbox_events AS event
            INNER JOIN eligible ON eligible.id = event.id;
            """;

    private final JdbcTemplate jdbc;

    public OutboxEventClaimRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public List<ClaimedOutboxEvent> claimBatch(int batchSize, int maxAttempts, int reservationSeconds) {
        jdbc.update("""
                UPDATE dbo.outbox_events
                SET status = 'FAILED',
                    locked_until = NULL,
                    claim_token = NULL,
                    last_error = COALESCE(last_error, 'Reservation expired after the final attempt.')
                WHERE status = 'PROCESSING'
                  AND locked_until <= SYSUTCDATETIME()
                  AND attempts >= ?
                """, maxAttempts);
        jdbc.update("""
                UPDATE dbo.outbox_events
                SET status = 'FAILED',
                    last_error = COALESCE(last_error, 'Maximum delivery attempts reached.')
                WHERE status = 'PENDING'
                  AND next_attempt_at <= SYSUTCDATETIME()
                  AND attempts >= ?
                """, maxAttempts);
        return jdbc.query(
                CLAIM_SQL,
                (resultSet, rowNum) -> mapClaimedEvent(resultSet),
                batchSize,
                maxAttempts,
                maxAttempts,
                reservationSeconds);
    }

    @Transactional
    public boolean markPublished(UUID eventId, UUID claimToken) {
        return jdbc.update("""
                UPDATE dbo.outbox_events
                SET status = 'PUBLISHED',
                    published_at = SYSUTCDATETIME(),
                    locked_until = NULL,
                    claim_token = NULL,
                    last_error = NULL
                WHERE id = ?
                  AND status = 'PROCESSING'
                  AND claim_token = ?
                """, eventId, claimToken) == 1;
    }

    @Transactional
    public boolean markFailed(
            UUID eventId,
            UUID claimToken,
            int attempts,
            int maxAttempts,
            int retryDelaySeconds,
            String error) {
        String nextStatus = attempts >= maxAttempts ? "FAILED" : "PENDING";
        return jdbc.update("""
                UPDATE dbo.outbox_events
                SET status = ?,
                    next_attempt_at = DATEADD(SECOND, ?, SYSUTCDATETIME()),
                    locked_until = NULL,
                    claim_token = NULL,
                    last_error = ?
                WHERE id = ?
                  AND status = 'PROCESSING'
                  AND claim_token = ?
                """, nextStatus, retryDelaySeconds, error, eventId, claimToken) == 1;
    }

    private ClaimedOutboxEvent mapClaimedEvent(ResultSet resultSet) throws SQLException {
        return new ClaimedOutboxEvent(
                UUID.fromString(resultSet.getString("id")),
                resultSet.getString("payload"),
                resultSet.getInt("attempts"),
                UUID.fromString(resultSet.getString("claim_token")));
    }
}
