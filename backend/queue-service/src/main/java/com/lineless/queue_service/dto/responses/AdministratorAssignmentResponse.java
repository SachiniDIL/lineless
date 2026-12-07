package com.lineless.queue_service.dto.responses;

import java.time.Instant;
import java.util.UUID;

public record AdministratorAssignmentResponse(
        UUID assignmentId,
        UUID adminUserId,
        UUID businessId,
        UUID queueId,
        UUID createdByUserId,
        Instant createdAt,
        UUID revokedByUserId,
        Instant revokedAt
) {
}
