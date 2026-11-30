package com.lineless.queue_service.dto.responses;

import com.lineless.queue_service.enums.QueueSessionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record QueueSessionDiscoveryResponse(
        UUID sessionId,
        UUID queueId,
        LocalDate sessionDate,
        QueueSessionStatus status,
        Instant scheduledStartAt,
        int capacity,
        long occupiedPlaces,
        int availablePlaces
) {
}
