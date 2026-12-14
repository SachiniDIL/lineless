package com.lineless.queue_service.dto.requests;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record GrantAdministratorAssignmentRequest(@NotNull UUID adminUserId) {
}
