package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.service.OutboxClaimService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.JsonNodeFactory;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@Import({OutboxClaimService.class, OutboxEventClaimRepository.class,
        OutboxClaimServiceTest.TestClockConfiguration.class})
class OutboxClaimServiceTest extends AbstractRepositoryTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxClaimService outboxClaimService;

    @Autowired
    private MutableClock clock;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldReclaimEventAfterLeaseExpiryWithANewToken() {
        OutboxEvent event = saveEvent();
        clock.setInstant(Instant.parse("2026-12-01T10:00:00Z"));

        var firstClaim = outboxClaimService.claimBatch(1, Duration.ofMinutes(5));
        assertThat(firstClaim.events()).extracting(e -> e.eventId()).containsExactly(event.getId());

        clock.setInstant(Instant.parse("2026-12-01T10:05:01Z"));
        var secondClaim = outboxClaimService.claimBatch(1, Duration.ofMinutes(5));

        assertThat(secondClaim.events()).extracting(e -> e.eventId()).containsExactly(event.getId());
        assertThat(secondClaim.claimToken()).isNotEqualTo(firstClaim.claimToken());
        outboxEventRepository.deleteById(event.getId());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void staleTokenCannotMarkOrReleaseAReclaimedEvent() {
        OutboxEvent event = saveEvent();
        clock.setInstant(Instant.parse("2026-12-01T11:00:00Z"));
        var claimA = outboxClaimService.claimBatch(1, Duration.ofMinutes(5));

        clock.setInstant(Instant.parse("2026-12-01T11:05:01Z"));
        var claimB = outboxClaimService.claimBatch(1, Duration.ofMinutes(5));
        assertThat(claimB.claimToken()).isNotEqualTo(claimA.claimToken());

        assertThat(outboxClaimService.markPublished(event.getId(), claimA.claimToken())).isFalse();
        assertThat(outboxClaimService.releaseClaim(event.getId(), claimA.claimToken())).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "select claim_token from outbox_events where id = ?", UUID.class, event.getId()
        )).isEqualTo(claimB.claimToken());
        assertThat(outboxClaimService.markPublished(event.getId(), claimB.claimToken())).isTrue();
        outboxEventRepository.deleteById(event.getId());
    }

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

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentClaimersKeepAggregateOrderButCanClaimOtherAggregates() throws Exception {
        UUID orderedAggregate = UUID.randomUUID();
        UUID independentAggregate = UUID.randomUUID();
        OutboxEvent first = saveEvent(orderedAggregate);
        OutboxEvent second = saveEvent(orderedAggregate);
        OutboxEvent independent = saveEvent(independentAggregate);
        Instant base = Instant.parse("2026-12-01T12:00:00Z");
        jdbcTemplate.update("update outbox_events set created_at = ? where id = ?",
                java.sql.Timestamp.from(base), first.getId());
        jdbcTemplate.update("update outbox_events set created_at = ? where id = ?",
                java.sql.Timestamp.from(base.plusSeconds(1)), second.getId());
        jdbcTemplate.update("update outbox_events set created_at = ? where id = ?",
                java.sql.Timestamp.from(base.plusMillis(500)), independent.getId());

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> firstPublisher = executor.submit(() -> {
                await(start);
                return outboxClaimService.claimBatch(1, Duration.ofMinutes(5));
            });
            Future<?> secondPublisher = executor.submit(() -> {
                await(start);
                return outboxClaimService.claimBatch(1, Duration.ofMinutes(5));
            });
            start.countDown();
            var claimOne = (com.lineless.queue_service.outbox.ClaimedOutboxBatch)
                    firstPublisher.get();
            var claimTwo = (com.lineless.queue_service.outbox.ClaimedOutboxBatch)
                    secondPublisher.get();

            Set<UUID> claimed = new HashSet<>();
            claimOne.events().forEach(e -> claimed.add(e.eventId()));
            claimTwo.events().forEach(e -> claimed.add(e.eventId()));
            assertThat(claimed).contains(first.getId(), independent.getId())
                    .doesNotContain(second.getId());

            var firstBatch = claimOne.events().stream().anyMatch(e -> e.eventId().equals(first.getId()))
                    ? claimOne : claimTwo;
            assertThat(outboxClaimService.markPublished(first.getId(), firstBatch.claimToken()))
                    .isTrue();
            var next = outboxClaimService.claimBatch(1, Duration.ofMinutes(5));
            assertThat(next.events()).extracting(e -> e.eventId()).containsExactly(second.getId());

            outboxEventRepository.deleteAllById(List.of(first.getId(), second.getId(), independent.getId()));
        } finally {
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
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

    @TestConfiguration
    static class TestClockConfiguration {
        @Bean
        @Primary
        MutableClock outboxTestClock() {
            return new MutableClock(Instant.parse("2026-12-01T09:00:00Z"));
        }
    }

    static class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            current = new AtomicReference<>(initial);
        }

        void setInstant(Instant instant) {
            current.set(instant);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current.get(); }
    }
}
