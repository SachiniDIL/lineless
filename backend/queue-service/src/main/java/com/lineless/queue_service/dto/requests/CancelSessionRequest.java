package com.lineless.queue_service.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CancelSessionRequest(
        @NotBlank
        @Size(max = 1000)
        String cancellationReason
) {
}
