package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;

public final class BusinessVisibility {

    private BusinessVisibility() {
    }

    public static boolean isVisible(Business business) {
        return business.isPublic();
    }
}
