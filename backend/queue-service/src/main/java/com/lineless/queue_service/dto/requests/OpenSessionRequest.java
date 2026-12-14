package com.lineless.queue_service.dto.requests;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.time.LocalDate;

public record OpenSessionRequest(
        @NotNull LocalDate sessionDate,
        @NotNull Instant scheduledStartAt
) {
}
