package com.lineless.queue_service.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CreateQueueRequest {

    @NotBlank
    @Size(max = 255)
    private String name;

    private String description;

    @Size(max = 10)
    private String ticketPrefix;

    @Positive
    private int maxCapacity;

    @Positive
    private int averageServiceTimeMinutes;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean isActive = true;

    public boolean getIsActive() {
        return isActive;
    }

    public void setIsActive(boolean isActive) {
        this.isActive = isActive;
    }
}
