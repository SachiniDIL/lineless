package com.lineless.queue_service.exception;

import java.util.Objects;

public class QueueValidationException extends RuntimeException {

    private final QueueValidationCategory category;

    public QueueValidationException(String message) {
        this(message, QueueValidationCategory.BAD_REQUEST);
    }

    public QueueValidationException(String message, QueueValidationCategory category) {
        super(message);
        this.category = Objects.requireNonNull(category, "category");
    }

    public QueueValidationCategory getCategory() {
        return category;
    }
}
