package com.lineless.queue_service.dto.responses;

import java.time.Instant;
import java.util.UUID;

public record QueueResponse(
        UUID id,
        UUID businessId,
        String name,
        String description,
        String ticketPrefix,
        int maxCapacity,
        int averageServiceTimeMinutes,
        boolean isActive,
        Instant createdAt,
        Instant updatedAt
) {
}
