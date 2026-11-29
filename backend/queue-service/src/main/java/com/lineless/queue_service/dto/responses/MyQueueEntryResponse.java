package com.lineless.queue_service.dto.responses;

import com.lineless.queue_service.enums.QueueEntryStatus;

import java.time.Instant;
import java.util.UUID;

public record MyQueueEntryResponse(
        UUID entryId,
        int ticketNumber,
        String ticketCode,
        QueueEntryStatus status,
        Instant joinedAt,
        Instant calledAt,
        Instant completedAt
) {
}
