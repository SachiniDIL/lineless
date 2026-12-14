package com.lineless.queue_service.service;

import com.lineless.queue_service.outbox.ClaimedOutboxBatch;
import com.lineless.queue_service.outbox.OutboxEventEnvelope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.concurrent.ExecutionException;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = "app.outbox.publisher.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OutboxEventPublisher {

    private static final String TOPIC = "queue-events";

    private final OutboxClaimService outboxClaimService;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${app.outbox.batch-size:100}")
    private int batchSize;

    @Value("${app.outbox.claim-lease:PT2M}")
    private Duration claimLease;

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval:1000}")
    public void publishPendingEvents() {
        ClaimedOutboxBatch batch;
        try {
            batch = outboxClaimService.claimBatch(batchSize, claimLease);
        } catch (RuntimeException exception) {
            log.error("Failed to claim pending outbox events", exception);
            return;
        }

        for (OutboxEventEnvelope event : batch.events()) {
            if (!publishClaimedEvent(event, batch)) {
                break;
            }
        }
    }

    private boolean publishClaimedEvent(OutboxEventEnvelope event, ClaimedOutboxBatch batch) {
        if (!outboxClaimService.renewClaim(event.eventId(), batch.claimToken(), claimLease)) {
            log.warn("Skipping outbox event {} because its claim is no longer active",
                    event.eventId());
            return true;
        }
        try {
            String message = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(TOPIC, event.aggregateId().toString(), message).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            releaseClaim(event, batch, exception);
            return false;
        } catch (ExecutionException | RuntimeException exception) {
            releaseClaim(event, batch, exception);
            return true;
        } catch (Exception exception) {
            releaseClaim(event, batch, exception);
            return true;
        }

        try {
            if (!outboxClaimService.markPublished(event.eventId(), batch.claimToken())) {
                log.error("Kafka acknowledged outbox event {}, but its claim was no longer active",
                        event.eventId());
            }
        } catch (RuntimeException exception) {
            log.error("Kafka acknowledged outbox event {}, but marking it published failed; "
                    + "it will be retried after its claim expires", event.eventId(), exception);
        }
        return true;
    }

    private void releaseClaim(
            OutboxEventEnvelope event,
            ClaimedOutboxBatch batch,
            Exception publishFailure
    ) {
        try {
            outboxClaimService.releaseClaim(event.eventId(), batch.claimToken());
        } catch (RuntimeException releaseFailure) {
            publishFailure.addSuppressed(releaseFailure);
        }
        log.error("Failed to publish outbox event {}; it remains pending for retry",
                event.eventId(), publishFailure);
    }
}
