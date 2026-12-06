package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.service.OutboxClaimService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@Import({OutboxClaimService.class, OutboxEventClaimRepository.class})
class OutboxClaimServiceTest extends AbstractRepositoryTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxClaimService outboxClaimService;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldExcludePublishedEventsAndAllowReleasedEventsToBeClaimedAgain() {
        OutboxEvent published = saveEvent();
        OutboxEvent retryable = saveEvent();

        var initialClaim = outboxClaimService.claimBatch(10, Duration.ofMinutes(2));
        assertThat(initialClaim.events()).extracting(event -> event.eventId())
                .containsExactlyInAnyOrder(published.getId(), retryable.getId());
        assertThat(outboxClaimService.markPublished(
                published.getId(), initialClaim.claimToken()
        )).isTrue();
        assertThat(outboxClaimService.releaseClaim(
                retryable.getId(), initialClaim.claimToken()
        )).isTrue();

        var nextClaim = outboxClaimService.claimBatch(10, Duration.ofMinutes(2));
        assertThat(nextClaim.events()).extracting(event -> event.eventId())
                .containsExactly(retryable.getId());
        assertThat(outboxClaimService.markPublished(
                retryable.getId(), nextClaim.claimToken()
        )).isTrue();
        assertThat(outboxClaimService.claimBatch(10, Duration.ofMinutes(2)).events()).isEmpty();

        outboxEventRepository.deleteAllById(List.of(published.getId(), retryable.getId()));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldGiveConcurrentPublishersDisjointClaims() throws Exception {
        List<OutboxEvent> events = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            events.add(saveEvent());
        }
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<List<UUID>> firstPublisher = executor.submit(() -> {
                start.await();
                return outboxClaimService.claimBatch(8, Duration.ofMinutes(2)).events()
                        .stream().map(event -> event.eventId()).toList();
            });
            Future<List<UUID>> secondPublisher = executor.submit(() -> {
                start.await();
                return outboxClaimService.claimBatch(8, Duration.ofMinutes(2)).events()
                        .stream().map(event -> event.eventId()).toList();
            });
            start.countDown();

            List<UUID> firstIds = firstPublisher.get();
            List<UUID> secondIds = secondPublisher.get();
            Set<UUID> union = new HashSet<>(firstIds);
            union.addAll(secondIds);

            assertThat(firstIds).doesNotContainAnyElementsOf(secondIds);
            assertThat(union).containsExactlyInAnyOrderElementsOf(
                    events.stream().map(OutboxEvent::getId).toList()
            );
        } finally {
            executor.shutdownNow();
            outboxEventRepository.deleteAllById(events.stream().map(OutboxEvent::getId).toList());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldHoldLaterEventsForAnAggregateUntilTheEarlierEventIsPublished() {
        UUID aggregateId = UUID.randomUUID();
        OutboxEvent firstEvent = saveEvent(aggregateId);
        OutboxEvent secondEvent = saveEvent(aggregateId);

        var firstClaim = outboxClaimService.claimBatch(10, Duration.ofMinutes(2));
        assertThat(firstClaim.events()).hasSize(1);
        UUID claimedEventId = firstClaim.events().getFirst().eventId();
        UUID laterEventId = firstEvent.getId().equals(claimedEventId)
                ? secondEvent.getId()
                : firstEvent.getId();

        assertThat(outboxClaimService.claimBatch(10, Duration.ofMinutes(2)).events())
                .isEmpty();
        assertThat(outboxClaimService.markPublished(claimedEventId, firstClaim.claimToken()))
                .isTrue();

        var nextClaim = outboxClaimService.claimBatch(10, Duration.ofMinutes(2));
        assertThat(nextClaim.events()).extracting(event -> event.eventId())
                .containsExactly(laterEventId);

        outboxEventRepository.deleteAllById(List.of(firstEvent.getId(), secondEvent.getId()));
    }

    private OutboxEvent saveEvent() {
        return saveEvent(UUID.randomUUID());
    }

    private OutboxEvent saveEvent(UUID aggregateId) {
        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);
        event.setAggregateType("QueueEntry");
        event.setAggregateId(aggregateId);
        event.setEventType("QUEUE_ENTRY_JOINED");
        event.setPayload(JsonNodeFactory.instance.objectNode());
        return outboxEventRepository.saveAndFlush(event);
    }
}
