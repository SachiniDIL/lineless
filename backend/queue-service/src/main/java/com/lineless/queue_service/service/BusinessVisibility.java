package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;

import java.util.Objects;
import java.util.UUID;

public final class BusinessVisibility {

    private BusinessVisibility() {
    }

    public static boolean isVisibleTo(Business business, UUID userId) {
        return business.isPublic() || Objects.equals(business.getCreatedByUserId(), userId);
    }
}
