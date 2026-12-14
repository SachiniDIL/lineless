package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.service.OutboxClaimService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.node.JsonNodeFactory;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import({OutboxClaimService.class, OutboxEventClaimRepository.class})
class OutboxEventRepositoryTest extends AbstractRepositoryTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxClaimService outboxClaimService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Test
    void shouldClaimUnpublishedEventsInCreationTimeOrderWithinBatchSize() {

        OutboxEvent laterUnpublishedEvent = createEvent(null);
        OutboxEvent publishedEvent = createEvent(
                Instant.parse("2026-01-01T10:10:00Z")
        );
        OutboxEvent earlierUnpublishedEvent = createEvent(null);

        Instant earlierCreatedAt = Instant.parse("2026-01-01T10:00:00Z");
        Instant laterCreatedAt = Instant.parse("2026-01-01T10:05:00Z");
        setCreatedAt(earlierUnpublishedEvent, earlierCreatedAt);
        setCreatedAt(laterUnpublishedEvent, laterCreatedAt);
        setCreatedAt(publishedEvent, Instant.parse("2026-01-01T09:55:00Z"));
        entityManager.clear();

        List<com.lineless.queue_service.outbox.OutboxEventEnvelope> unpublishedEvents =
                outboxClaimService.claimBatch(2, Duration.ofMinutes(2)).events();

        assertThat(unpublishedEvents)
                .extracting(event -> event.eventId())
                .containsExactly(
                        earlierUnpublishedEvent.getId(),
                        laterUnpublishedEvent.getId()
                );
        assertThat(unpublishedEvents)
                .extracting(event -> event.occurredAt())
                .containsExactly(earlierCreatedAt, laterCreatedAt);
    }

    private OutboxEvent createEvent(Instant publishedAt) {
        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);

        event.setAggregateType("QueueEntry");
        event.setAggregateId(UUID.randomUUID());
        event.setEventType("QueueEntryCreated");
        event.setPayload(JsonNodeFactory.instance.objectNode());
        event.setPublishedAt(publishedAt);

        return outboxEventRepository.saveAndFlush(event);
    }

    private void setCreatedAt(OutboxEvent event, Instant createdAt) {
        jdbcTemplate.update(
                "UPDATE outbox_events SET created_at = ? WHERE id = ?",
                Timestamp.from(createdAt),
                event.getId()
        );
    }
}
