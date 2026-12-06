package com.lineless.queue_service.outbox;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

public record OutboxEventEnvelope(
        UUID eventId,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        Instant occurredAt,
        JsonNode payload
) {
}
