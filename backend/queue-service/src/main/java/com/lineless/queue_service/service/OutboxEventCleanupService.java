package com.lineless.queue_service.service;

import com.lineless.queue_service.config.OutboxCleanupProperties;
import com.lineless.queue_service.repository.OutboxEventCleanupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxEventCleanupService {

    private final OutboxEventCleanupRepository cleanupRepository;
    private final OutboxCleanupProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.outbox.cleanup.interval}")
    public void cleanupPublishedEvents() {
        cleanupOneBatch();
    }

    public int cleanupOneBatch() {
        if (!properties.isEnabled()) {
            return 0;
        }

        Instant publishedBefore = clock.instant().minus(properties.getRetention());
        try {
            int deletedRows = cleanupRepository.deleteEligibleBatch(
                    publishedBefore,
                    properties.getBatchSize()
            );
            log.info("Outbox cleanup batch deleted {} published rows older than {}",
                    deletedRows, publishedBefore);
            return deletedRows;
        } catch (RuntimeException exception) {
            log.error("Outbox cleanup batch failed for rows published before {}",
                    publishedBefore, exception);
            return 0;
        }
    }
}
