package com.lineless.queue_service.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.outbox.cleanup")
public class OutboxCleanupProperties {

    private boolean enabled;
    private Duration retention = Duration.ofDays(30);
    private int batchSize = 500;
    private Duration interval = Duration.ofHours(1);

    @PostConstruct
    void validate() {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("Outbox cleanup retention must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("Outbox cleanup batch size must be positive");
        }
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("Outbox cleanup interval must be positive");
        }
    }
}
