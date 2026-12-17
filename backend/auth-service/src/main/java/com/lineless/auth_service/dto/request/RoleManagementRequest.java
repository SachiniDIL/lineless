package com.lineless.auth_service.dto.request;

import com.lineless.auth_service.entity.UserRole;
import jakarta.validation.constraints.NotNull;

public record RoleManagementRequest(@NotNull UserRole role) { }
