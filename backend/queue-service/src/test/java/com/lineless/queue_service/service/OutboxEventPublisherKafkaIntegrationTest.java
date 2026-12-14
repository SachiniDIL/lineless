package com.lineless.queue_service.service;

import com.lineless.queue_service.config.PostgresTestContainer;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.repository.OutboxEventRepository;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.publisher.enabled=false")
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OutboxEventPublisherKafkaIntegrationTest {

    private static final String TOPIC = "queue-events";
    private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer(
            DockerImageName.parse("apache/kafka:4.1.0")
    );

    @Autowired
    private OutboxClaimService outboxClaimService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID savedEventId;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.configureProperties(registry);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("app.jwt.issuer", () -> "https://test-issuer");
        registry.add("app.jwt.audience", () -> "test-audience");
        registry.add("app.jwt.public-key-location", () -> TEST_PUBLIC_KEY_PATH.toString());
    }

    @AfterEach
    void removeTestOutboxEvent() {
        if (savedEventId != null) {
            outboxEventRepository.deleteById(savedEventId);
        }
    }

    @Test
    void publishesOutboxEventToKafkaAndMarksItPublishedAfterAcknowledgement() throws Exception {
        createTopic();

        UUID aggregateId = UUID.randomUUID();
        Instant occurredAt = Instant.parse("2020-01-02T03:04:05.123456Z");
        var payload = JsonNodeFactory.instance.objectNode()
                .put("entryId", UUID.randomUUID().toString())
                .put("ticketNumber", 27)
                .put("status", "CANCELLED");

        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);
        event.setAggregateType("QueueEntry");
        event.setAggregateId(aggregateId);
        event.setEventType("QUEUE_ENTRY_CANCELLED");
        event.setPayload(payload);
        OutboxEvent savedEvent = outboxEventRepository.saveAndFlush(event);
        savedEventId = savedEvent.getId();
        jdbcTemplate.update(
                "UPDATE outbox_events SET created_at = ? WHERE id = ?",
                java.sql.Timestamp.from(occurredAt),
                savedEventId
        );

        Properties consumerProperties = new Properties();
        consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-it-" + UUID.randomUUID());
        consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProperties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties)) {
            consumer.subscribe(List.of(TOPIC));
            awaitConsumerAssignment(consumer);

            OutboxEventPublisher publisher = new OutboxEventPublisher(
                    outboxClaimService,
                    kafkaTemplate,
                    objectMapper
            );
            ReflectionTestUtils.setField(publisher, "batchSize", 1);
            ReflectionTestUtils.setField(publisher, "claimLease", Duration.ofMinutes(2));

            publisher.publishPendingEvents();

            ConsumerRecord<String, String> record = awaitEvent(consumer, savedEventId);
            assertThat(record.topic()).isEqualTo(TOPIC);
            assertThat(record.key()).isEqualTo(aggregateId.toString());

            var envelope = objectMapper.readTree(record.value());
            assertThat(envelope.get("eventId").asString()).isEqualTo(savedEventId.toString());
            assertThat(envelope.get("eventType").asString()).isEqualTo("QUEUE_ENTRY_CANCELLED");
            assertThat(envelope.get("aggregateType").asString()).isEqualTo("QueueEntry");
            assertThat(envelope.get("aggregateId").asString()).isEqualTo(aggregateId.toString());
            assertThat(envelope.get("occurredAt").asString()).isEqualTo(occurredAt.toString());
            assertThat(envelope.get("payload")).isEqualTo(payload);
        }

        assertThat(outboxEventRepository.findById(savedEventId))
                .get()
                .extracting(OutboxEvent::getPublishedAt)
                .isNotNull();
    }

    private void createTopic() throws Exception {
        Properties adminProperties = new Properties();
        adminProperties.put("bootstrap.servers", KAFKA.getBootstrapServers());
        try (AdminClient adminClient = AdminClient.create(adminProperties)) {
            adminClient.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1)))
                    .all()
                    .get(10, TimeUnit.SECONDS);
        }
    }

    private void awaitConsumerAssignment(KafkaConsumer<String, String> consumer) {
        Instant deadline = Instant.now().plusSeconds(10);
        while (consumer.assignment().isEmpty() && Instant.now().isBefore(deadline)) {
            consumer.poll(Duration.ofMillis(100));
        }
        assertThat(consumer.assignment()).isNotEmpty();
    }

    private ConsumerRecord<String, String> awaitEvent(
            KafkaConsumer<String, String> consumer,
            UUID eventId
    ) throws Exception {
        Instant deadline = Instant.now().plusSeconds(15);
        while (Instant.now().isBefore(deadline)) {
            for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(250))) {
                var envelope = objectMapper.readTree(record.value());
                if (eventId.toString().equals(envelope.get("eventId").asString())) {
                    return record;
                }
            }
        }
        throw new AssertionError("Timed out waiting for outbox event " + eventId);
    }

    private static Path createTestPublicKeyFile() {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            byte[] encodedKey = keyPairGenerator.generateKeyPair().getPublic().getEncoded();
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                    + "\n-----END PUBLIC KEY-----\n";
            Path publicKeyFile = Files.createTempFile("queue-outbox-kafka-test-jwt-public-", ".pem");
            Files.writeString(publicKeyFile, pem);
            publicKeyFile.toFile().deleteOnExit();
            return publicKeyFile;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create test JWT public key", exception);
        }
    }
}
