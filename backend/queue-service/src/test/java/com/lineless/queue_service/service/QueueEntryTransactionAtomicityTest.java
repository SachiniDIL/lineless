package com.lineless.queue_service.service;

import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.OutboxEventRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "app.outbox.publisher.enabled=false")
@ActiveProfiles("test")
class QueueEntryTransactionAtomicityTest {

    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Autowired private QueueEntryService queueEntryService;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private QueueRepository queueRepository;
    @Autowired private QueueSessionRepository queueSessionRepository;
    @Autowired private QueueEntryRepository queueEntryRepository;
    @Autowired private QueueOperationRepository queueOperationRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManager entityManager;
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
    }

    @Test
    void joinQueueRollsBackEntryTicketCounterAuditAndOutboxTogether() {
        UUID customerId = UUID.randomUUID();
        QueueSession session = createOpenSession(customerId);
        int initialTicketCounter = session.getNextTicketNumber();
        authenticateAsCustomer(customerId);

        AtomicReference<UUID> createdEntryId = new AtomicReference<>();
        AtomicReference<UUID> createdOutboxEventId = new AtomicReference<>();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            QueueEntry entry = queueEntryService.joinQueue(sessionId);
            createdEntryId.set(entry.getId());

            entityManager.flush();

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM queue_entries WHERE id = ?",
                    Integer.class,
                    entry.getId()
            )).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM queue_operations
                    WHERE queue_entry_id = ? AND operation_type = 'JOINED'
                    """, Integer.class, entry.getId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM outbox_events
                    WHERE aggregate_type = 'QueueEntry'
                      AND aggregate_id = ?
                      AND event_type = 'QUEUE_ENTRY_JOINED'
                    """, Integer.class, entry.getId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT next_ticket_number FROM queue_sessions WHERE id = ?",
                    Integer.class,
                    sessionId
            )).isEqualTo(initialTicketCounter + 1);

            createdOutboxEventId.set(jdbcTemplate.queryForObject("""
                    SELECT id FROM outbox_events
                    WHERE aggregate_type = 'QueueEntry'
                      AND aggregate_id = ?
                      AND event_type = 'QUEUE_ENTRY_JOINED'
                    """, UUID.class, entry.getId()));

            throw new DeliberateRollbackException();
        })).isInstanceOf(DeliberateRollbackException.class);

        assertThat(createdEntryId.get()).isNotNull();
        assertThat(createdOutboxEventId.get()).isNotNull();
        assertThat(queueEntryRepository.findById(createdEntryId.get())).isEmpty();
        assertThat(queueOperationRepository.findByQueueEntryIdOrderByCreatedAtAsc(
                createdEntryId.get())).isEmpty();
        assertThat(outboxEventRepository.findById(createdOutboxEventId.get())).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT next_ticket_number FROM queue_sessions WHERE id = ?",
                Integer.class,
                sessionId
        )).isEqualTo(initialTicketCounter);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM outbox_events
                WHERE id = ? AND published_at IS NULL
                """, Integer.class, createdOutboxEventId.get())).isZero();
    }

    private QueueSession createOpenSession(UUID creatorUserId) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(creatorUserId);
        business.setName("Atomicity test business " + UUID.randomUUID());
        business.setTimezone("Asia/Colombo");
        business.setPublic(true);
        business = businessRepository.saveAndFlush(business);
        businessId = business.getId();

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Atomicity test queue " + UUID.randomUUID());
        queue.setMaxCapacity(20);
        queue.setAverageServiceTimeMinutes(5);
        queue.setActive(true);
        queue = queueRepository.saveAndFlush(queue);
        queueId = queue.getId();

        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setQueue(queue);
        session.setSessionDate(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Colombo")));
        session.setStatus(QueueSessionStatus.OPEN);
        session.setCapacity(20);
        session.setNextTicketNumber(1);
        session.setScheduledStartAt(Instant.now().minusSeconds(60));
        session.setOpenedAt(Instant.now().minusSeconds(60));
        session = queueSessionRepository.saveAndFlush(session);
        sessionId = session.getId();
        return session;
    }

    private void authenticateAsCustomer(UUID customerId) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("atomicity-test-token")
                .header("alg", "RS256")
                .subject(customerId.toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                jwt,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))
        ));
    }

    private static Path createTestPublicKeyFile() {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            byte[] encodedKey = keyPairGenerator.generateKeyPair().getPublic().getEncoded();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                    + "\n-----END PUBLIC KEY-----\n";
            Path publicKeyFile = Files.createTempFile("queue-entry-atomicity-test-jwt-public-", ".pem");
            Files.writeString(publicKeyFile, pem);
            publicKeyFile.toFile().deleteOnExit();
            return publicKeyFile;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create test JWT public key", exception);
        }
    }

    private static final class DeliberateRollbackException extends RuntimeException {
    }
}
