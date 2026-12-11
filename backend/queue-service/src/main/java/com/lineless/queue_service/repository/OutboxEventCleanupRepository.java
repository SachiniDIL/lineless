package com.lineless.queue_service.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;

@Repository
@RequiredArgsConstructor
public class OutboxEventCleanupRepository {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int deleteEligibleBatch(Instant publishedBefore, int batchSize) {
        return jdbcTemplate.update("""
                WITH eligible AS (
                    SELECT id
                    FROM outbox_events
                    WHERE published_at IS NOT NULL
                      AND published_at < ?
                      AND claim_token IS NULL
                      AND claim_expires_at IS NULL
                    ORDER BY published_at, id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM outbox_events AS event
                USING eligible
                WHERE event.id = eligible.id
                """, Timestamp.from(publishedBefore), batchSize);
    }
}
