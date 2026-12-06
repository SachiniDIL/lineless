package com.lineless.queue_service.outbox;

import java.util.List;
import java.util.UUID;

public record ClaimedOutboxBatch(UUID claimToken, List<OutboxEventEnvelope> events) {
}
