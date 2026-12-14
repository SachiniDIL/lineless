package com.lineless.queue_service.service;

import com.lineless.queue_service.config.OutboxCleanupProperties;
import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.outbox.OutboxEventEnvelope;
import com.lineless.queue_service.repository.OutboxEventRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.node.JsonNodeFactory;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.cleanup.interval=PT24H")
@ActiveProfiles("test")
class OutboxEventCleanupIntegrationTest {

    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Autowired private OutboxEventCleanupService cleanupService;
    @Autowired private OutboxCleanupProperties cleanupProperties;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private OutboxClaimService outboxClaimService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;

    private final List<UUID> createdEventIds = new ArrayList<>();

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.configureProperties(registry);
        registry.add("app.jwt.issuer", () -> "https://test-issuer");
        registry.add("app.jwt.audience", () -> "test-audience");
        registry.add("app.jwt.public-key-location", TEST_PUBLIC_KEY_PATH::toString);
    }

    @BeforeEach
    void enableManualCleanupRuns() {
        cleanupProperties.setEnabled(true);
        cleanupProperties.setRetention(Duration.ofDays(30));
        cleanupProperties.setBatchSize(500);
    }

    @AfterEach
    void cleanUpEventsAndRestoreDisabledState() {
        cleanupProperties.setEnabled(false);
        if (!createdEventIds.isEmpty()) {
            outboxEventRepository.deleteAllById(createdEventIds);
            createdEventIds.clear();
        }
    }

    @Test
    void deletesOnlyOldPublishedUnclaimedRows() {
        Instant now = Instant.now();
        OutboxEvent oldPublished = createEvent(now.minus(Duration.ofDays(31)));
        OutboxEvent recentPublished = createEvent(now.minus(Duration.ofDays(29)));
        OutboxEvent oldPublishedWithActiveClaim = createEvent(now.minus(Duration.ofDays(31)));
        OutboxEvent oldPublishedWithExpiredClaim = createEvent(now.minus(Duration.ofDays(31)));
        setClaim(oldPublishedWithActiveClaim, now.plus(Duration.ofMinutes(5)));
        setClaim(oldPublishedWithExpiredClaim, now.minus(Duration.ofMinutes(5)));

        assertThat(cleanupService.cleanupOneBatch()).isEqualTo(1);

        assertThat(outboxEventRepository.findById(oldPublished.getId())).isEmpty();
        assertThat(outboxEventRepository.findById(recentPublished.getId())).isPresent();
        assertThat(outboxEventRepository.findById(oldPublishedWithActiveClaim.getId())).isPresent();
        assertThat(outboxEventRepository.findById(oldPublishedWithExpiredClaim.getId())).isPresent();
    }

    @Test
    void retainsUnpublishedRowsIncludingActiveAndExpiredClaimsAndExpiredClaimCanBeReclaimed() {
        Instant now = Instant.now();
        OutboxEvent unpublished = createEvent(null);
        OutboxEvent activelyClaimed = createEvent(null);
        OutboxEvent expiredClaim = createEvent(null);
        setClaim(activelyClaimed, now.plus(Duration.ofMinutes(5)));
        setClaim(expiredClaim, now.minus(Duration.ofMinutes(5)));

        assertThat(cleanupService.cleanupOneBatch()).isZero();
        assertThat(outboxEventRepository.findById(unpublished.getId())).isPresent();
        assertThat(outboxEventRepository.findById(activelyClaimed.getId())).isPresent();
        assertThat(outboxEventRepository.findById(expiredClaim.getId())).isPresent();

        var reclaimedBatch = outboxClaimService.claimBatch(100, Duration.ofMinutes(5));
        assertThat(reclaimedBatch.events())
                .extracting(OutboxEventEnvelope::eventId)
                .contains(expiredClaim.getId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT claim_token FROM outbox_events WHERE id = ?",
                UUID.class,
                expiredClaim.getId()
        )).isEqualTo(reclaimedBatch.claimToken());
    }

    @Test
    void cleanupInvocationDeletesNoMoreThanConfiguredBatchSize() {
        cleanupProperties.setBatchSize(2);
        List<OutboxEvent> oldPublishedEvents = new ArrayList<>();
        Instant oldPublishedAt = Instant.now().minus(Duration.ofDays(31));
        for (int index = 0; index < 5; index++) {
            oldPublishedEvents.add(createEvent(oldPublishedAt));
        }

        assertThat(cleanupService.cleanupOneBatch()).isEqualTo(2);
        assertThat(outboxEventRepository.findAllById(
                oldPublishedEvents.stream().map(OutboxEvent::getId).toList()
        )).hasSize(3);
    }

    @Test
    void skipsLockedEligibleRowAndDeletesItOnALaterRun() throws Exception {
        OutboxEvent oldPublished = createEvent(Instant.now().minus(Duration.ofDays(31)));
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id FROM outbox_events WHERE id = ? FOR UPDATE")) {
                statement.setObject(1, oldPublished.getId());
                try (var resultSet = statement.executeQuery()) {
                    assertThat(resultSet.next()).isTrue();
                }
            }

            Future<Integer> cleanup = executor.submit(cleanupService::cleanupOneBatch);
            assertThat(cleanup.get(5, TimeUnit.SECONDS)).isZero();
            assertThat(outboxEventRepository.findById(oldPublished.getId())).isPresent();
            connection.rollback();
        } finally {
            executor.shutdownNow();
        }
        assertThat(executor.awaitTermination(5, TimeUnit.SECONDS))
                .as("cleanup worker should terminate before the timeout")
                .isTrue();

        assertThat(cleanupService.cleanupOneBatch()).isEqualTo(1);
        assertThat(outboxEventRepository.findById(oldPublished.getId())).isEmpty();
    }

    @Test
    void disabledCleanupDoesNotDeleteEligibleRows() {
        OutboxEvent oldPublished = createEvent(Instant.now().minus(Duration.ofDays(31)));
        cleanupProperties.setEnabled(false);

        assertThat(cleanupService.cleanupOneBatch()).isZero();
        assertThat(outboxEventRepository.findById(oldPublished.getId())).isPresent();
    }

    private OutboxEvent createEvent(Instant publishedAt) {
        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);
        event.setAggregateType("QueueEntry");
        event.setAggregateId(UUID.randomUUID());
        event.setEventType("QUEUE_ENTRY_JOINED");
        event.setPayload(JsonNodeFactory.instance.objectNode());
        event.setPublishedAt(publishedAt);
        OutboxEvent savedEvent = outboxEventRepository.saveAndFlush(event);
        createdEventIds.add(savedEvent.getId());
        return savedEvent;
    }

    private void setClaim(OutboxEvent event, Instant claimExpiresAt) {
        jdbcTemplate.update("""
                UPDATE outbox_events
                SET claim_token = ?, claim_expires_at = ?
                WHERE id = ?
                """, UUID.randomUUID(), java.sql.Timestamp.from(claimExpiresAt), event.getId());
    }

    private static Path createTestPublicKeyFile() {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            byte[] encodedKey = keyPairGenerator.generateKeyPair().getPublic().getEncoded();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                    + "\n-----END PUBLIC KEY-----\n";
            Path publicKeyFile = Files.createTempFile("queue-outbox-cleanup-test-jwt-public-", ".pem");
            Files.writeString(publicKeyFile, pem);
            publicKeyFile.toFile().deleteOnExit();
            return publicKeyFile;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create test JWT public key", exception);
        }
    }
}
