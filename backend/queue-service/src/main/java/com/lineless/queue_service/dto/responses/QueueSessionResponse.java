package com.lineless.queue_service.dto.responses;

import com.lineless.queue_service.enums.QueueSessionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record QueueSessionResponse(
        UUID id,
        UUID queueId,
        LocalDate sessionDate,
        QueueSessionStatus status,
        Instant scheduledStartAt,
        int capacity,
        int nextTicketNumber,
        String cancellationReason,
        Instant openedAt,
        Instant closedAt,
        Instant createdAt
) {
}
