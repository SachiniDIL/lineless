package com.lineless.queue_service.service;

import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.entity.QueueOperation;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.publisher.enabled=false")
@ActiveProfiles("test")
class QueueEntryJoinConcurrencyTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Colombo");
    private static final List<QueueEntryStatus> ACTIVE_STATUSES = List.of(
            QueueEntryStatus.WAITING,
            QueueEntryStatus.CALLED
    );
    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Autowired private QueueEntryService queueEntryService;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private QueueRepository queueRepository;
    @Autowired private QueueSessionRepository queueSessionRepository;
    @Autowired private QueueEntryRepository queueEntryRepository;
    @Autowired private QueueOperationRepository queueOperationRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private UUID businessId;
    private UUID queueId;
    private UUID sessionId;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.configureProperties(registry);
        registry.add("app.jwt.issuer", () -> "https://test-issuer");
        registry.add("app.jwt.audience", () -> "test-audience");
        registry.add("app.jwt.public-key-location", () -> TEST_PUBLIC_KEY_PATH.toString());
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        if (sessionId != null) {
            jdbcTemplate.update("""
                    DELETE FROM outbox_events
                    WHERE aggregate_type = 'QueueEntry'
                      AND aggregate_id IN (SELECT id FROM queue_entries WHERE session_id = ?)
                    """, sessionId);
            jdbcTemplate.update("""
                    DELETE FROM queue_operations
                    WHERE queue_entry_id IN (SELECT id FROM queue_entries WHERE session_id = ?)
                    """, sessionId);
            jdbcTemplate.update("DELETE FROM queue_entries WHERE session_id = ?", sessionId);
            jdbcTemplate.update("DELETE FROM queue_sessions WHERE id = ?", sessionId);
        }
        if (queueId != null) {
            jdbcTemplate.update("DELETE FROM queues WHERE id = ?", queueId);
        }
        if (businessId != null) {
            jdbcTemplate.update("DELETE FROM businesses WHERE id = ?", businessId);
        }
        businessId = null;
        queueId = null;
        sessionId = null;
    }

    @Test
    void concurrentDifferentCustomersReceiveUniqueTicketsWhenCapacityAllowsBoth() throws Exception {
        UUID firstCustomer = UUID.randomUUID();
        UUID secondCustomer = UUID.randomUUID();
        QueueSession session = createOpenSession(2, 41);

        List<JoinOutcome> outcomes = runConcurrentJoins(session.getId(), firstCustomer, secondCustomer);

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.succeeded()).isTrue());
        List<QueueEntry> createdEntries = outcomes.stream().map(JoinOutcome::entry).toList();
        assertThat(createdEntries).extracting(QueueEntry::getTicketNumber)
                .containsExactlyInAnyOrder(41, 42);
        assertThat(createdEntries).extracting(QueueEntry::getId).doesNotHaveDuplicates();
        assertSessionState(session.getId(), 43, 2);
        assertOneJoinOperationAndEventPerEntry(createdEntries);
    }

    @Test
    void concurrentDifferentCustomersCannotExceedTheLastCapacitySlot() throws Exception {
        UUID firstCustomer = UUID.randomUUID();
        UUID secondCustomer = UUID.randomUUID();
        QueueSession session = createOpenSession(3, 3);
        saveActiveEntry(session, UUID.randomUUID(), 1);
        saveActiveEntry(session, UUID.randomUUID(), 2);

        List<JoinOutcome> outcomes = runConcurrentJoins(session.getId(), firstCustomer, secondCustomer);

        assertThat(outcomes.stream().filter(JoinOutcome::succeeded)).hasSize(1);
        List<JoinOutcome> conflicts = outcomes.stream().filter(outcome -> !outcome.succeeded()).toList();
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.getFirst().conflict().getCategory())
                .isEqualTo(QueueValidationCategory.CONFLICT);
        assertThat(conflicts.getFirst().conflict().getMessage()).contains("reached its capacity");

        List<QueueEntry> createdEntries = outcomes.stream()
                .filter(JoinOutcome::succeeded)
                .map(JoinOutcome::entry)
                .toList();
        assertThat(createdEntries).hasSize(1);
        assertThat(createdEntries.getFirst().getTicketNumber()).isEqualTo(3);
        assertSessionState(session.getId(), 4, 3);
        assertOneJoinOperationAndEventPerEntry(createdEntries);
        assertThat(countOperationsForSession(session.getId(), "JOINED")).isEqualTo(1);
        assertThat(countOutboxEventsForSession(session.getId(), "QUEUE_ENTRY_JOINED")).isEqualTo(1);
    }

    @Test
    void concurrentJoinRequestsFromSameCustomerCreateOnlyOneActiveEntry() throws Exception {
        UUID customerId = UUID.randomUUID();
        QueueSession session = createOpenSession(5, 12);

        List<JoinOutcome> outcomes = runConcurrentJoins(session.getId(), customerId, customerId);

        assertThat(outcomes.stream().filter(JoinOutcome::succeeded)).hasSize(1);
        List<JoinOutcome> conflicts = outcomes.stream().filter(outcome -> !outcome.succeeded()).toList();
        assertThat(conflicts).hasSize(1);
        assertThat(conflicts.getFirst().conflict().getCategory())
                .isEqualTo(QueueValidationCategory.CONFLICT);
        assertThat(conflicts.getFirst().conflict().getMessage())
                .contains("already has an active entry");

        List<QueueEntry> activeEntries = queueEntryRepository
                .findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(session.getId(), customerId)
                .stream()
                .filter(entry -> ACTIVE_STATUSES.contains(entry.getStatus()))
                .toList();
        assertThat(activeEntries).hasSize(1);
        assertThat(activeEntries.getFirst().getTicketNumber()).isEqualTo(12);
        assertSessionState(session.getId(), 13, 1);
        assertOneJoinOperationAndEventPerEntry(activeEntries);
    }

    private List<JoinOutcome> runConcurrentJoins(
            UUID targetSessionId,
            UUID firstCustomer,
            UUID secondCustomer
    ) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch workersReady = new CountDownLatch(2);
        CountDownLatch startTogether = new CountDownLatch(1);
        List<Future<JoinOutcome>> futures = new ArrayList<>(2);
        try {
            futures.add(executor.submit(() -> joinAsCustomer(
                    targetSessionId, firstCustomer, workersReady, startTogether)));
            futures.add(executor.submit(() -> joinAsCustomer(
                    targetSessionId, secondCustomer, workersReady, startTogether)));

            if (!workersReady.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Join workers did not become ready before the timeout");
            }
            startTogether.countDown();

            return List.of(
                    getResult(futures.get(0)),
                    getResult(futures.get(1))
            );
        } finally {
            startTogether.countDown();
            futures.forEach(future -> future.cancel(true));
            executor.shutdownNow();
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Join workers did not terminate before the timeout");
            }
        }
    }

    private JoinOutcome joinAsCustomer(
            UUID targetSessionId,
            UUID customerId,
            CountDownLatch workersReady,
            CountDownLatch startTogether
    ) {
        SecurityContextHolder.getContext().setAuthentication(authenticationFor(customerId));
        try {
            workersReady.countDown();
            if (!startTogether.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for concurrent join start");
            }
            try {
                return JoinOutcome.success(queueEntryService.joinQueue(targetSessionId));
            } catch (QueueValidationException conflict) {
                return JoinOutcome.conflict(conflict);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to start queue join", exception);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private JoinOutcome getResult(Future<JoinOutcome> future)
            throws InterruptedException, ExecutionException, java.util.concurrent.TimeoutException {
        return future.get(20, TimeUnit.SECONDS);
    }

    private QueueSession createOpenSession(int capacity, int nextTicketNumber) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Concurrent join business " + UUID.randomUUID());
        business.setTimezone(BUSINESS_ZONE.getId());
        business.setPublic(true);
        business = businessRepository.saveAndFlush(business);
        businessId = business.getId();

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Concurrent join queue " + UUID.randomUUID());
        queue.setMaxCapacity(capacity);
        queue.setAverageServiceTimeMinutes(5);
        queue.setActive(true);
        queue = queueRepository.saveAndFlush(queue);
        queueId = queue.getId();

        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setQueue(queue);
        session.setSessionDate(LocalDate.now(BUSINESS_ZONE));
        session.setStatus(QueueSessionStatus.OPEN);
        session.setNextTicketNumber(nextTicketNumber);
        session.setCapacity(capacity);
        session.setScheduledStartAt(Instant.now().minusSeconds(60));
        session.setOpenedAt(Instant.now().minusSeconds(60));
        session = queueSessionRepository.saveAndFlush(session);
        sessionId = session.getId();
        return session;
    }

    private void saveActiveEntry(QueueSession session, UUID customerId, int ticketNumber) {
        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setSession(session);
        entry.setCustomerUserId(customerId);
        entry.setTicketNumber(ticketNumber);
        entry.setTicketCode("Q" + String.format("%03d", ticketNumber));
        entry.setStatus(QueueEntryStatus.WAITING);
        queueEntryRepository.saveAndFlush(entry);
    }

    private void assertSessionState(UUID targetSessionId, int expectedNextTicket, long expectedActiveCount) {
        QueueSession persistedSession = queueSessionRepository.findById(targetSessionId).orElseThrow();
        assertThat(persistedSession.getNextTicketNumber()).isEqualTo(expectedNextTicket);
        assertThat(queueEntryRepository.countBySessionIdAndStatusIn(
                targetSessionId, ACTIVE_STATUSES)).isEqualTo(expectedActiveCount);
    }

    private void assertOneJoinOperationAndEventPerEntry(List<QueueEntry> entries) {
        for (QueueEntry entry : entries) {
            List<QueueOperation> operations =
                    queueOperationRepository.findByQueueEntryIdOrderByCreatedAtAsc(entry.getId());
            assertThat(operations)
                    .singleElement()
                    .extracting(QueueOperation::getOperationType)
                    .isEqualTo(QueueOperationType.JOINED);
            assertThat(countOutboxEvents(entry.getId(), "QUEUE_ENTRY_JOINED")).isEqualTo(1);
        }
    }

    private long countOperationsForSession(UUID targetSessionId, String operationType) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM queue_operations qo
                JOIN queue_entries qe ON qe.id = qo.queue_entry_id
                WHERE qe.session_id = ? AND qo.operation_type = ?
                """, Long.class, targetSessionId, operationType);
    }

    private long countOutboxEventsForSession(UUID targetSessionId, String eventType) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM outbox_events oe
                WHERE oe.event_type = ?
                  AND oe.aggregate_type = 'QueueEntry'
                  AND oe.aggregate_id IN (SELECT id FROM queue_entries WHERE session_id = ?)
                """, Long.class, eventType, targetSessionId);
    }

    private long countOutboxEvents(UUID aggregateId, String eventType) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM outbox_events
                WHERE aggregate_type = 'QueueEntry' AND aggregate_id = ? AND event_type = ?
                """, Long.class, aggregateId, eventType);
    }

    private static JwtAuthenticationToken authenticationFor(UUID customerId) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("concurrent-join-token")
                .header("alg", "RS256")
                .subject(customerId.toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    private static Path createTestPublicKeyFile() {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            byte[] encodedKey = keyPairGenerator.generateKeyPair().getPublic().getEncoded();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                    + "\n-----END PUBLIC KEY-----\n";
            Path publicKeyFile = Files.createTempFile("queue-entry-join-concurrency-jwt-public-", ".pem");
            Files.writeString(publicKeyFile, pem);
            publicKeyFile.toFile().deleteOnExit();
            return publicKeyFile;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create test JWT public key", exception);
        }
    }

    private record JoinOutcome(QueueEntry entry, QueueValidationException conflict) {

        private static JoinOutcome success(QueueEntry entry) {
            return new JoinOutcome(entry, null);
        }

        private static JoinOutcome conflict(QueueValidationException conflict) {
            return new JoinOutcome(null, conflict);
        }

        private boolean succeeded() {
            return entry != null;
        }
    }
}
