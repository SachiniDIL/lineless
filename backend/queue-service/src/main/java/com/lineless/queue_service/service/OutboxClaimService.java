package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.outbox.ClaimedOutboxBatch;
import com.lineless.queue_service.outbox.OutboxEventEnvelope;
import com.lineless.queue_service.repository.OutboxEventClaimRepository;
import com.lineless.queue_service.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OutboxClaimService {

    private final OutboxEventClaimRepository claimRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final Clock clock;

    @Transactional
    public ClaimedOutboxBatch claimBatch(int batchSize, Duration claimLease) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Outbox batch size must be positive");
        }
        if (claimLease == null || claimLease.isNegative() || claimLease.isZero()) {
            throw new IllegalArgumentException("Outbox claim lease must be positive");
        }

        Instant now = clock.instant();
        UUID claimToken = UUID.randomUUID();
        List<UUID> claimedIds = claimRepository.claimBatch(
                claimToken,
                now,
                now.plus(claimLease),
                batchSize
        );
        List<OutboxEventEnvelope> events = outboxEventRepository.findAllById(claimedIds)
                .stream()
                .map(this::toEnvelope)
                .sorted((left, right) -> {
                    int createdAtOrder = left.occurredAt().compareTo(right.occurredAt());
                    return createdAtOrder != 0
                            ? createdAtOrder
                            : left.eventId().compareTo(right.eventId());
                })
                .toList();
        return new ClaimedOutboxBatch(claimToken, events);
    }

    @Transactional
    public boolean markPublished(UUID eventId, UUID claimToken) {
        return claimRepository.markPublished(eventId, claimToken, clock.instant()) == 1;
    }

    @Transactional
    public boolean renewClaim(UUID eventId, UUID claimToken, Duration claimLease) {
        Instant now = clock.instant();
        return claimRepository.renewClaim(
                eventId,
                claimToken,
                now,
                now.plus(claimLease)
        ) == 1;
    }

    @Transactional
    public boolean releaseClaim(UUID eventId, UUID claimToken) {
        return claimRepository.releaseClaim(eventId, claimToken) == 1;
    }

    private OutboxEventEnvelope toEnvelope(OutboxEvent event) {
        return new OutboxEventEnvelope(
                event.getId(),
                event.getEventType(),
                event.getAggregateType(),
                event.getAggregateId(),
                event.getCreatedAt(),
                event.getPayload()
        );
    }
}
