package com.lineless.queue_service.dto.responses;

import java.time.Instant;
import java.util.UUID;

public record BusinessResponse(
        UUID id,
        String name,
        String description,
        String category,
        String address,
        String phone,
        String timezone,
        boolean isPublic,
        Instant createdAt,
        Instant updatedAt
) {
}
