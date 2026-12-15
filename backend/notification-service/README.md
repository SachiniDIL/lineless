# Notification Service

## Service overview

Notification Service is currently a small Spring Boot Kafka consumer scaffold. Its only implemented application behavior is to receive Kafka records from one configured topic and write their metadata and raw value to the application log. It does not currently send emails, persist notifications, expose REST endpoints, or own a database.

| Item | Current implementation |
|---|---|
| Java / Spring Boot | Java 21 / Spring Boot 4.1.2 |
| Default port | `8084` |
| Main dependencies | Spring Boot Actuator, Spring Kafka, Spring Mail (no mail-sending code currently uses it) |
| Message source | Kafka |
| Database | None configured |

See the root [README](../../README.md), [architecture design](../../DESIGN.md), and shared [development guide](../../docs/development.md) for the wider LineLess system and local infrastructure instructions.

## Current Kafka consumer

`QueueJoinedConsumer` listens using Spring Kafka's `@KafkaListener`. It subscribes to the topic in `notification.kafka.queue-joined-topic`, falling back to `queue-joined`, and uses the configured consumer group. The checked-in property values are:

| Property | Current value | Purpose |
|---|---|---|
| `spring.kafka.bootstrap-servers` | `localhost:9092` | Kafka bootstrap address for a host-run process |
| `spring.kafka.consumer.group-id` | `notification-service-group` | Consumer group identifier |
| `spring.kafka.consumer.auto-offset-reset` | `earliest` | Start at the earliest available offset when this group has no committed offset |
| `spring.kafka.consumer.key-deserializer` | `StringDeserializer` | Reads the record key as a string |
| `spring.kafka.consumer.value-deserializer` | `StringDeserializer` | Reads the record value as a string |
| `notification.kafka.queue-joined-topic` | `queue-joined` | Topic subscribed to by the listener |

On receipt, the listener logs the topic, partition, offset, key, and full record value at `INFO`. It does not parse or validate the value, send an email, write to a database, or perform application-level deduplication. The raw value is logged without redaction; avoid placing sensitive data in messages until logging is made safe for the contract.

No application-specific retry policy, dead-letter topic, or idempotency store is implemented. Kafka offset handling is left to Spring Kafka defaults; the application does not configure manual acknowledgement.

## Integration with Queue Service

Queue Service publishes to **`queue-events`**. Notification Service currently subscribes to **`queue-joined`**. The local Kafka initialization script creates both topic names, but creating a topic does not connect a producer to a consumer. Since the Queue Service producer writes its records to `queue-events`, this listener does not receive those records through its current subscription. End-to-end notification integration is not working.

Before connecting the services, agree and implement the same topic and message contract on both sides. The consumer must then parse the agreed event envelope, decide which event types it handles, make processing idempotent, and define retry/dead-letter behavior appropriate to delivery failures. Queue Service remains the owner of queue data; Notification Service should use the event contents or an agreed service API rather than query Queue Service's database directly.

## Event contract

Notification Service currently defines no event DTO, schema, or expected payload fields. Its listener accepts `ConsumerRecord<String, String>` and treats the key and value as opaque strings.

The Queue Service producer's verified envelope is JSON with `eventId`, `eventType`, `aggregateType`, `aggregateId`, `occurredAt`, and `payload`. It uses `aggregateId` as the Kafka record key and publishes that envelope to `queue-events`. Queue Service delivery is at least once, so duplicate records are possible and consumers should deduplicate by stable `eventId`. These are Queue Service producer facts; they are not a contract currently parsed or enforced by Notification Service.

## Configuration and profiles

The service has one checked-in `application.properties`; there are no service-specific `application-dev.properties` or `application-prod.properties` files. Compose sets `SPRING_PROFILES_ACTIVE=dev`, but no Notification Service profile-specific settings are present.

Spring Boot environment-variable overrides can be used for the checked-in properties:

- `SPRING_KAFKA_BOOTSTRAP_SERVERS` overrides `spring.kafka.bootstrap-servers`.
- `SPRING_KAFKA_CONSUMER_GROUP_ID` overrides the consumer group.
- `SPRING_KAFKA_CONSUMER_AUTO_OFFSET_RESET`, `SPRING_KAFKA_CONSUMER_KEY_DESERIALIZER`, and `SPRING_KAFKA_CONSUMER_VALUE_DESERIALIZER` override their corresponding consumer properties.
- `NOTIFICATION_KAFKA_QUEUE_JOINED_TOPIC` overrides `notification.kafka.queue-joined-topic`.
- `SERVER_PORT` can override the HTTP port.

For a host-run process with the repository's local Kafka broker, the checked-in bootstrap value `localhost:9092` is the host listener. The Compose service currently sets `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:9092`, but the broker's internal Compose listener is advertised at `kafka:19092`; `kafka:9092` is not the configured internal listener. Also, the Notification Service directory currently has no Dockerfile, so its Compose build definition cannot build a container from checked-in files. These are local integration limitations, not working deployment configuration.

## Running and testing

Start the local Kafka infrastructure following the [development guide](../../docs/development.md). Then, from a PowerShell terminal in the service directory, run:

```powershell
.\mvnw.cmd spring-boot:run
```

The service uses port `8084` by default and connects to `localhost:9092` unless overridden. It can be built and its tests run with:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

There is one existing test, `NotificationServiceApplicationTests.contextLoads`, which checks that the Spring application context starts. It does not produce or consume a Kafka record and does not verify email delivery. The test dependencies include Spring Kafka test support, but the current test does not use a broker or Testcontainers.

There is no Notification Service Dockerfile and no Notification-specific GitHub Actions workflow in the repository. The Auth and Queue workflows do not verify this service.

## Current limitations and future work

### Implemented

- Kafka listener for the configured `queue-joined` topic.
- String deserialization for record keys and values.
- Logging of received record metadata and full value.
- Spring Mail dependency is present, but no mail-sending implementation uses it.

### Not implemented / planned

- Subscription to Queue Service's `queue-events` topic and parsing of its envelope.
- Event-type filtering and customer notification behavior.
- Email delivery or integration with an email provider.
- Idempotent processing and duplicate-event storage.
- Application-specific retry, dead-letter handling, and operational monitoring.
- Correct container-to-container Kafka bootstrap configuration, a Dockerfile, and service CI.

Treat these as future work, not available service capabilities. Update this document when the consumer contract, delivery behavior, configuration, or deployment support changes.
