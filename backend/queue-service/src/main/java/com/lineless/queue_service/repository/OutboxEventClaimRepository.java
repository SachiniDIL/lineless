package com.lineless.queue_service.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class OutboxEventClaimRepository {

    private final JdbcTemplate jdbcTemplate;

    public List<UUID> claimBatch(
            UUID claimToken,
            Instant now,
            Instant claimExpiresAt,
            int batchSize
    ) {
        return jdbcTemplate.query("""
                WITH claimable AS (
                    SELECT id
                    FROM outbox_events AS candidate
                    WHERE candidate.published_at IS NULL
                      AND (candidate.claim_expires_at IS NULL OR candidate.claim_expires_at <= ?)
                      AND NOT EXISTS (
                          SELECT 1
                          FROM outbox_events AS earlier
                          WHERE earlier.aggregate_type = candidate.aggregate_type
                            AND earlier.aggregate_id = candidate.aggregate_id
                            AND earlier.published_at IS NULL
                            AND (earlier.created_at, earlier.id)
                                < (candidate.created_at, candidate.id)
                      )
                    ORDER BY candidate.created_at ASC, candidate.id ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events AS event
                SET claim_token = ?, claim_expires_at = ?
                FROM claimable
                WHERE event.id = claimable.id
                RETURNING event.id
                """,
                (resultSet, rowNum) -> resultSet.getObject("id", UUID.class),
                Timestamp.from(now),
                batchSize,
                claimToken,
                Timestamp.from(claimExpiresAt)
        );
    }

    public int markPublished(UUID eventId, UUID claimToken, Instant publishedAt) {
        return jdbcTemplate.update("""
                UPDATE outbox_events
                SET published_at = ?, claim_token = NULL, claim_expires_at = NULL
                WHERE id = ? AND claim_token = ? AND published_at IS NULL
                """, Timestamp.from(publishedAt), eventId, claimToken);
    }

    public int renewClaim(
            UUID eventId,
            UUID claimToken,
            Instant now,
            Instant claimExpiresAt
    ) {
        return jdbcTemplate.update("""
                UPDATE outbox_events
                SET claim_expires_at = ?
                WHERE id = ? AND claim_token = ? AND published_at IS NULL
                  AND claim_expires_at > ?
                """, Timestamp.from(claimExpiresAt), eventId, claimToken, Timestamp.from(now));
    }

    public int releaseClaim(UUID eventId, UUID claimToken) {
        return jdbcTemplate.update("""
                UPDATE outbox_events
                SET claim_token = NULL, claim_expires_at = NULL
                WHERE id = ? AND claim_token = ? AND published_at IS NULL
                """, eventId, claimToken);
    }
}
