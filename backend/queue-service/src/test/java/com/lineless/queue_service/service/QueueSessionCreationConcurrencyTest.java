package com.lineless.queue_service.service;

import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminBusinessAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import com.lineless.queue_service.repository.SessionOperationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class QueueSessionCreationConcurrencyTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Colombo");
    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Autowired private QueueSessionService queueSessionService;
    @Autowired private AdministratorAssignmentService assignmentService;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BusinessAdminAssignmentRepository assignmentRepository;
    @Autowired private QueueAdminBusinessAssignmentRepository queueAdminBusinessAssignmentRepository;
    @Autowired private QueueAdminAssignmentRepository queueAdminAssignmentRepository;
    @Autowired private QueueRepository queueRepository;
    @Autowired private QueueSessionRepository sessionRepository;
    @Autowired private SessionOperationRepository sessionOperationRepository;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.configureProperties(registry);
        registry.add("app.jwt.issuer", () -> "https://test-issuer");
        registry.add("app.jwt.audience", () -> "test-audience");
        registry.add("app.jwt.public-key-location", () -> TEST_PUBLIC_KEY_PATH.toString());
    }

    @Test
    void concurrentDifferentStartsBothSucceedAndSameStartHasOneConflict() throws Exception {
        UUID actorId = UUID.randomUUID();
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(actorId);
        business.setName("Concurrent schedule business " + UUID.randomUUID());
        business = businessRepository.saveAndFlush(business);

        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(BusinessAdminAssignment.class);
        assignment.setBusiness(business);
        assignment.setAdminUserId(actorId);
        assignment.setCreatedByUserId(actorId);
        assignmentRepository.saveAndFlush(assignment);

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Concurrent queue");
        queue.setMaxCapacity(20);
        queue.setAverageServiceTimeMinutes(5);
        queue = queueRepository.saveAndFlush(queue);

        LocalDate date = LocalDate.now(BUSINESS_ZONE).plusDays(1);
        UUID queueId = queue.getId();
        List<SimpleGrantedAuthority> authorities = List.of(
                new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN"));

        var differentTimes = runTogether(
                () -> queueSessionService.openSession(queueId, actorId, authorities, date,
                        date.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant()),
                () -> queueSessionService.openSession(queueId, actorId, authorities, date,
                        date.atTime(18, 0).atZone(BUSINESS_ZONE).toInstant())
        );
        assertThat(differentTimes).allSatisfy(result -> assertThat(result).isInstanceOf(QueueSession.class));
        assertThat(sessionRepository.findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                queueId, date, date)).hasSize(2);

        LocalDate secondDate = date.plusDays(1);
        var sameTimes = runTogether(
                () -> queueSessionService.openSession(queueId, actorId, authorities, secondDate,
                        secondDate.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant()),
                () -> queueSessionService.openSession(queueId, actorId, authorities, secondDate,
                        secondDate.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant())
        );
        assertThat(sameTimes).filteredOn(QueueSession.class::isInstance).hasSize(1);
        assertThat(sameTimes).filteredOn(QueueValidationException.class::isInstance).hasSize(1);
        assertThat(sessionRepository.findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                queueId, secondDate, secondDate)).hasSize(1);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void queueAdminLosesSessionManagementImmediatelyAfterQueueAssignmentRevocation() {
        UUID businessAdminId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(businessAdminId);
        business.setName("Revocation business " + UUID.randomUUID());
        business.setTimezone("Asia/Colombo");
        business = businessRepository.saveAndFlush(business);

        BusinessAdminAssignment businessAdminAssignment =
                BeanUtils.instantiateClass(BusinessAdminAssignment.class);
        businessAdminAssignment.setBusiness(business);
        businessAdminAssignment.setAdminUserId(businessAdminId);
        businessAdminAssignment.setCreatedByUserId(businessAdminId);
        assignmentRepository.saveAndFlush(businessAdminAssignment);

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Revocation queue " + UUID.randomUUID());
        queue.setMaxCapacity(20);
        queue.setAverageServiceTimeMinutes(5);
        queue.setActive(true);
        queue = queueRepository.saveAndFlush(queue);

        QueueAdminBusinessAssignment parent =
                BeanUtils.instantiateClass(QueueAdminBusinessAssignment.class);
        parent.setBusinessId(business.getId());
        parent.setBusiness(business);
        parent.setAdminUserId(queueAdminId);
        parent.setCreatedByUserId(businessAdminId);
        parent = queueAdminBusinessAssignmentRepository.saveAndFlush(parent);

        QueueAdminAssignment child = BeanUtils.instantiateClass(QueueAdminAssignment.class);
        child.setQueueAdminBusinessAssignmentId(parent.getId());
        child.setQueueAdminBusinessAssignment(parent);
        child.setBusinessId(business.getId());
        child.setQueueId(queue.getId());
        child.setQueue(queue);
        child.setCreatedByUserId(businessAdminId);
        child = queueAdminAssignmentRepository.saveAndFlush(child);

        LocalDate sessionDate = LocalDate.now(BUSINESS_ZONE).plusDays(1);
        QueueSession session = queueSessionService.openSession(
                queue.getId(),
                businessAdminId,
                List.of(new SimpleGrantedAuthority("ROLE_USER")),
                sessionDate,
                sessionDate.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant()
        );

        List<SimpleGrantedAuthority> queueAdminAuthorities = List.of(
                new SimpleGrantedAuthority("ROLE_USER")
        );
        QueueSession pausedSession = queueSessionService.pauseSession(
                session.getId(), queueAdminId, queueAdminAuthorities
        );
        assertThat(pausedSession.getStatus()).isEqualTo(QueueSessionStatus.PAUSED);
        int operationsBeforeRevocation = sessionOperationRepository
                .findBySessionIdOrderByCreatedAtAsc(session.getId()).size();

        // This test has no surrounding transaction, so the service commits before the next call.
        authenticate(businessAdminId, "ROLE_USER");
        assignmentService.revokeQueueAdminQueue(business.getId(), queue.getId(), child.getId());
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, business.getId(), queue.getId()
        )).isFalse();

        assertThatThrownBy(() -> queueSessionService.pauseSession(
                session.getId(), queueAdminId, queueAdminAuthorities
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThat(sessionRepository.findById(session.getId()))
                .get().extracting(QueueSession::getStatus)
                .isEqualTo(QueueSessionStatus.PAUSED);
        assertThat(sessionOperationRepository.findBySessionIdOrderByCreatedAtAsc(session.getId()))
                .hasSize(operationsBeforeRevocation);
    }

    private static void authenticate(UUID userId, String role) {
        var authentication = new JwtAuthenticationToken(
                Jwt.withTokenValue("revocation-test-token")
                        .header("alg", "none")
                        .subject(userId.toString())
                        .issuedAt(java.time.Instant.now())
                        .expiresAt(java.time.Instant.now().plusSeconds(300))
                        .build(),
                List.of(new SimpleGrantedAuthority(role))
        );
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @SafeVarargs
    private final List<Object> runTogether(CheckedSupplier<QueueSession>... operations) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(operations.length);
        CountDownLatch ready = new CountDownLatch(operations.length);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = java.util.Arrays.stream(operations)
                    .map(operation -> executor.submit(() -> {
                        ready.countDown();
                        if (!start.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Timed out awaiting concurrent start");
                        }
                        try {
                            return operation.get();
                        } catch (QueueValidationException exception) {
                            return exception;
                        }
                    })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return futures.stream().map(future -> {
                try {
                    return future.get(20, TimeUnit.SECONDS);
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            }).toList();
        } finally {
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    private static Path createTestPublicKeyFile() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            byte[] encodedKey = generator.generateKeyPair().getPublic().getEncoded();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                    + "\n-----END PUBLIC KEY-----\n";
            Path path = Files.createTempFile("queue-session-test-jwt-", ".pem");
            Files.writeString(path, pem);
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create test JWT public key", exception);
        }
    }
}
