package com.lineless.queue_service.service;

import com.lineless.queue_service.outbox.ClaimedOutboxBatch;
import com.lineless.queue_service.outbox.OutboxEventEnvelope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxEventPublisherTest {

    @Mock
    private OutboxClaimService outboxClaimService;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private OutboxEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxEventPublisher(outboxClaimService, kafkaTemplate, objectMapper);
        ReflectionTestUtils.setField(publisher, "batchSize", 25);
        ReflectionTestUtils.setField(publisher, "claimLease", Duration.ofMinutes(2));
    }

    @Test
    void shouldPublishEnvelopeAndMarkEventOnlyAfterKafkaAcknowledges() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        UUID claimToken = UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-12-01T10:15:30Z");
        OutboxEventEnvelope event = new OutboxEventEnvelope(
                eventId,
                "QUEUE_ENTRY_JOINED",
                "QueueEntry",
                aggregateId,
                occurredAt,
                JsonNodeFactory.instance.objectNode().put("ticketNumber", 14)
        );
        when(outboxClaimService.claimBatch(25, Duration.ofMinutes(2)))
                .thenReturn(new ClaimedOutboxBatch(claimToken, List.of(event)));
        when(outboxClaimService.renewClaim(eventId, claimToken, Duration.ofMinutes(2)))
                .thenReturn(true);
        when(outboxClaimService.markPublished(eventId, claimToken)).thenReturn(true);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publishPendingEvents();

        ArgumentCaptor<String> topic = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        InOrder order = org.mockito.Mockito.inOrder(
                outboxClaimService, kafkaTemplate
        );
        order.verify(outboxClaimService).renewClaim(eventId, claimToken, Duration.ofMinutes(2));
        order.verify(kafkaTemplate).send(topic.capture(), key.capture(), value.capture());
        order.verify(outboxClaimService).markPublished(eventId, claimToken);

        assertThat(topic.getValue()).isEqualTo("queue-events");
        assertThat(key.getValue()).isEqualTo(aggregateId.toString());
        var envelope = objectMapper.readTree(value.getValue());
        assertThat(envelope.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(envelope.get("eventType").asString()).isEqualTo("QUEUE_ENTRY_JOINED");
        assertThat(envelope.get("aggregateType").asString()).isEqualTo("QueueEntry");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(aggregateId.toString());
        assertThat(envelope.get("occurredAt").asString()).isEqualTo(occurredAt.toString());
        assertThat(envelope.get("payload").get("ticketNumber").asInt()).isEqualTo(14);
        verify(outboxClaimService, never()).releaseClaim(eventId, claimToken);
    }

    @Test
    void shouldReleaseClaimAndLeaveEventPendingWhenKafkaPublishingFails() {
        UUID eventId = UUID.randomUUID();
        UUID claimToken = UUID.randomUUID();
        OutboxEventEnvelope event = event(eventId);
        when(outboxClaimService.claimBatch(25, Duration.ofMinutes(2)))
                .thenReturn(new ClaimedOutboxBatch(claimToken, List.of(event)));
        when(outboxClaimService.renewClaim(eventId, claimToken, Duration.ofMinutes(2)))
                .thenReturn(true);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new IllegalStateException("Kafka unavailable")
                ));

        publisher.publishPendingEvents();

        verify(outboxClaimService).releaseClaim(eventId, claimToken);
        verify(outboxClaimService, never()).markPublished(eq(eventId), eq(claimToken));
    }

    @Test
    void shouldRetrySameEventWhenKafkaAcknowledgesButDatabaseMarkFails() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        UUID firstClaimToken = UUID.randomUUID();
        UUID retryClaimToken = UUID.randomUUID();
        var payload = JsonNodeFactory.instance.objectNode()
                .put("entryId", UUID.randomUUID().toString())
                .put("ticketNumber", 42);
        OutboxEventEnvelope originalEvent = new OutboxEventEnvelope(
                eventId,
                "QUEUE_ENTRY_JOINED",
                "QueueEntry",
                aggregateId,
                Instant.parse("2026-12-01T10:15:30Z"),
                payload
        );
        when(outboxClaimService.claimBatch(25, Duration.ofMinutes(2)))
                .thenReturn(new ClaimedOutboxBatch(firstClaimToken, List.of(originalEvent)))
                .thenReturn(new ClaimedOutboxBatch(retryClaimToken, List.of(originalEvent)));
        when(outboxClaimService.renewClaim(eventId, firstClaimToken, Duration.ofMinutes(2)))
                .thenReturn(true);
        when(outboxClaimService.renewClaim(eventId, retryClaimToken, Duration.ofMinutes(2)))
                .thenReturn(true);
        AtomicBoolean published = new AtomicBoolean(false);
        when(outboxClaimService.markPublished(eventId, firstClaimToken))
                .thenThrow(new IllegalStateException("PostgreSQL acknowledgement failed"));
        when(outboxClaimService.markPublished(eventId, retryClaimToken)).thenAnswer(invocation -> {
            published.set(true);
            return true;
        });
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publishPendingEvents();

        assertThat(published).isFalse();
        verify(outboxClaimService, never()).releaseClaim(eventId, firstClaimToken);

        publisher.publishPendingEvents();

        assertThat(published).isTrue();
        ArgumentCaptor<String> serializedMessages = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate, org.mockito.Mockito.times(2))
                .send(eq("queue-events"), eq(aggregateId.toString()), serializedMessages.capture());
        var firstMessage = objectMapper.readTree(serializedMessages.getAllValues().get(0));
        var retriedMessage = objectMapper.readTree(serializedMessages.getAllValues().get(1));
        assertThat(firstMessage.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(retriedMessage.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(firstMessage.get("payload")).isEqualTo(retriedMessage.get("payload"));
        assertThat(firstMessage.get("payload").get("ticketNumber").asInt()).isEqualTo(42);

        InOrder order = org.mockito.Mockito.inOrder(kafkaTemplate, outboxClaimService);
        order.verify(kafkaTemplate).send(eq("queue-events"), eq(aggregateId.toString()), anyString());
        order.verify(outboxClaimService).markPublished(eventId, firstClaimToken);
        order.verify(kafkaTemplate).send(eq("queue-events"), eq(aggregateId.toString()), anyString());
        order.verify(outboxClaimService).markPublished(eventId, retryClaimToken);
    }

    @Test
    void shouldNotSendWhenThereAreNoUnpublishedEventsToClaim() {
        when(outboxClaimService.claimBatch(25, Duration.ofMinutes(2)))
                .thenReturn(new ClaimedOutboxBatch(UUID.randomUUID(), List.of()));

        publisher.publishPendingEvents();

        verify(kafkaTemplate, never()).send(anyString(), anyString(), anyString());
    }

    private OutboxEventEnvelope event(UUID eventId) {
        return new OutboxEventEnvelope(
                eventId,
                "QUEUE_ENTRY_JOINED",
                "QueueEntry",
                UUID.randomUUID(),
                Instant.parse("2026-12-01T10:15:30Z"),
                JsonNodeFactory.instance.objectNode()
        );
    }
}
