package com.lineless.queue_service.dto.responses;

import com.lineless.queue_service.enums.QueueSessionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record QueueSessionSummaryResponse(
        UUID sessionId,
        QueueSessionStatus status,
        LocalDate sessionDate,
        Instant scheduledStartAt,
        int capacity,
        long activeTicketCount,
        int availableSpaces,
        boolean isFull,
        int nextTicketNumber,
        String nextTicketCode
) {
}
