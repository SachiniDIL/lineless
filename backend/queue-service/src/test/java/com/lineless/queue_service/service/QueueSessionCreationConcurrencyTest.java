package com.lineless.queue_service.service;

import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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

@SpringBootTest
@ActiveProfiles("test")
class QueueSessionCreationConcurrencyTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Colombo");
    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Autowired private QueueSessionService queueSessionService;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BusinessAdminAssignmentRepository assignmentRepository;
    @Autowired private QueueRepository queueRepository;
    @Autowired private QueueSessionRepository sessionRepository;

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
