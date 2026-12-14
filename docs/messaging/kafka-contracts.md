# Kafka Event Contracts

This document records the Kafka paths and event data currently implemented in LineLess. See the [root README](../../README.md), [architecture design](../../DESIGN.md), [Queue Service README](../../backend/queue-service/README.md), and [Notification Service README](../../backend/notification-service/README.md) for related project and service details.

## 1. Messaging overview

Kafka is the asynchronous event transport in the current design. Queue Service writes event rows to its PostgreSQL transactional outbox and publishes them to Kafka. Notification Service has a Kafka listener, but it currently subscribes to a different topic and only logs records. There is no working Queue-to-Notification event path today.

```mermaid
flowchart LR
    Queue[Queue Service]
    DB[(Queue PostgreSQL outbox)]
    Notify[Notification Service]
    subgraph Kafka[Local Kafka]
        QEvents[queue-events]
        QJoined[queue-joined]
    end

    Queue -->|Domain transaction + outbox row| DB
    DB -->|Scheduled publisher; key = aggregateId| QEvents
    QJoined -->|Current listener subscription| Notify
    QEvents -.->|Planned: align consumer topic and contract| Notify
```

Queue Service is the only current producer identified in application code. Notification Service is the current application consumer. The local topic initializer also creates `turn-called` and `queue-completed`, but no current producer or consumer in the service code uses those topics. The current Notification listener is configured for `queue-joined`; it does not parse the Queue Service envelope or send email.

## 2. Kafka infrastructure

### Local broker and listeners

Docker Compose runs `apache/kafka:4.1.0` in combined KRaft broker/controller mode. The local listener configuration is plaintext and intended for development:

| Listener | Advertised address | Intended client |
|---|---|---|
| Internal broker/client | `kafka:19092` | Containers on the Compose network, including Queue Service and topic initializer |
| External client | `localhost:9092` | Applications/tools running on the host |
| Controller | `kafka:9093` | Kafka controller quorum inside the Compose network |

Queue Service Compose configuration uses `kafka:19092`. Notification Service's current Compose environment instead sets `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:9092`. That is not the broker's advertised internal address: the external listener advertises `localhost:9092`, which a container would resolve to itself. This is a configuration mismatch to correct when containerized Notification Service is brought into use. For a host-run Notification process, its default `localhost:9092` is the intended external listener.

### Topic provisioning

The local `kafka-topic-init` service waits until Kafka responds, then runs `infrastructure/docker/kafka/create-topics.sh` using the internal address `kafka:19092`. Queue Service waits for this initializer to complete successfully in the base Compose configuration. The script uses Kafka's topic administration CLI and `--if-not-exists`; it is safe to run again. It creates the local topics `queue-joined`, `turn-called`, `queue-completed`, and `queue-events` with one partition and replication factor one. It explicitly configures `queue-events` retention to `604800000` ms (seven days) and reapplies that setting on later runs.

| Topic | Local purpose / use | Local partitions | Replication | Retention explicitly set by initializer |
|---|---|---:|---:|---|
| `queue-events` | Queue Service transactional outbox producer | 1 | 1 | 7 days (`604800000` ms) |
| `queue-joined` | Current Notification Service subscription | 1 | 1 | No topic-specific value in the initializer |
| `turn-called` | Created locally; no current service-code consumer/producer found | 1 | 1 | No topic-specific value in the initializer |
| `queue-completed` | Created locally; no current service-code consumer/producer found | 1 | 1 | No topic-specific value in the initializer |

The production Compose overlay disables the local topic initializer; it still inherits the base local Kafka broker and does not provide a production topic-provisioning mechanism. Production deployment must create `queue-events` before starting Queue Service and select partition count, replication, retention, broker authentication, encryption, and availability settings suitable for that environment. The local single-broker plaintext settings are not production durability or security settings.

## 3. Queue Service producer and event contract

### Transactional outbox

Queue Service saves a domain change and its outbox record in the same PostgreSQL transaction. If the domain transaction rolls back, its outbox row rolls back too. A scheduled publisher later claims pending rows, serializes and sends them. This keeps a committed domain change from depending on a direct Kafka send during the request transaction.

The publisher sends JSON to `queue-events`. It uses the outbox `aggregateId` UUID as the Kafka record key. The envelope's `eventId` is the outbox row UUID, and `occurredAt` is populated from the outbox creation timestamp (`createdAt`).

| Envelope field | Meaning |
|---|---|
| `eventId` | Stable UUID identifying this outbox event. Consumers should use it for deduplication. |
| `eventType` | Event name listed below. |
| `aggregateType` | Currently `QueueEntry` or `QueueSession`. |
| `aggregateId` | UUID of that entry or session aggregate; also the Kafka record key. |
| `occurredAt` | Outbox row creation instant. |
| `payload` | Event-specific JSON object described below. |

### Event types currently created

The following names are verified in `QueueEntryService` and `QueueSessionService`:

| Event type | Aggregate type and ID | Payload fields |
|---|---|---|
| `QUEUE_ENTRY_JOINED` | `QueueEntry`, entry ID | `entryId`, `sessionId`, `queueId`, `customerUserId`, `ticketNumber`, `ticketCode`, `status` |
| `QUEUE_ENTRY_CALLED` | `QueueEntry`, entry ID | Same queue-entry fields |
| `QUEUE_ENTRY_COMPLETED` | `QueueEntry`, entry ID | Same queue-entry fields |
| `QUEUE_ENTRY_SKIPPED` | `QueueEntry`, entry ID | Same queue-entry fields |
| `QUEUE_ENTRY_LEFT` | `QueueEntry`, entry ID | Same queue-entry fields |
| `QUEUE_ENTRY_RECALLED` | `QueueEntry`, entry ID | Same queue-entry fields |
| `QUEUE_ENTRY_CANCELLED` | `QueueEntry`, entry ID | Same queue-entry fields plus `cancellationReason` |
| `QUEUE_SESSION_OPENED` | `QueueSession`, session ID | `sessionId`, `queueId`, `sessionDate`, `status`, `capacity` |
| `QUEUE_SESSION_PAUSED` | `QueueSession`, session ID | Same session fields |
| `QUEUE_SESSION_RESUMED` | `QueueSession`, session ID | Same session fields |
| `QUEUE_SESSION_CLOSED` | `QueueSession`, session ID | Same session fields |
| `QUEUE_SESSION_CANCELLED` | `QueueSession`, session ID | Same session fields plus `cancellationReason` |

Queue-entry `status` is the entry status after the operation. Session `status` is the session status after its transition. Cancellation of a session emits the session event and one entry event for each entry changed from `WAITING` or `CALLED` to `CANCELLED`; those records have different aggregate IDs. Consumers must not rely on ordering between the session aggregate and its entry aggregates.

A representative serialized entry event has this shape (UUIDs and values are illustrative):

```json
{
  "eventId": "11111111-1111-4111-8111-111111111111",
  "eventType": "QUEUE_ENTRY_JOINED",
  "aggregateType": "QueueEntry",
  "aggregateId": "22222222-2222-4222-8222-222222222222",
  "occurredAt": "2026-12-01T10:15:30Z",
  "payload": {
    "entryId": "22222222-2222-4222-8222-222222222222",
    "sessionId": "33333333-3333-4333-8333-333333333333",
    "queueId": "44444444-4444-4444-8444-444444444444",
    "customerUserId": "55555555-5555-4555-8555-555555555555",
    "ticketNumber": 1,
    "ticketCode": "Q001",
    "status": "WAITING"
  }
}
```

Treat the fields above as the current code contract, not a separately versioned schema; the envelope has no version field. Changes to event names or payload structure need coordinated consumer and documentation updates.

## 4. Outbox claiming, publishing, and retries

Queue Service polls for pending events at a configurable fixed delay (default `1000` ms) and claims batches (default size `100`) with a configured lease (default `PT5M`). The claim query uses PostgreSQL `FOR UPDATE SKIP LOCKED`, so concurrent publisher instances can claim different rows without waiting on the same locked candidates. The claim transaction commits before the publisher sends to Kafka.

Each claimed batch receives a UUID claim token. Before a send, the publisher renews the lease. Acknowledgement and claim release database updates include the token, so an old publisher cannot mark or release a claim that has since been replaced by another token. The default topic is hard-coded as `queue-events` in the publisher.

For a candidate event, the claim query excludes it while any earlier unpublished event exists for the same `(aggregateType, aggregateId)`, ordered by `(createdAt, eventId)`. This prevents a later event for the same aggregate from being claimed ahead of its earlier event, including across publisher instances. Different aggregates can progress independently. The Kafka key is also the aggregate ID so records for one aggregate go to one partition; the local topic currently has one partition.

The producer uses string serializers and `acks=all`. The publisher waits for the Kafka send future to complete before writing `publishedAt` in PostgreSQL.

- If Kafka send fails, Queue Service attempts to release the claim. If release also fails or the process stops, the lease expiry makes the event eligible for a later claim.
- If Kafka acknowledges but the database update that marks the event published fails, the event remains pending and can be sent again after the claim expires.
- If send succeeds but the process stops before saving `publishedAt`, a later retry may also publish a duplicate.

Therefore delivery is **at least once**, not exactly once. A send that outlasts its lease can be duplicated if another publisher reclaims the event; claim-token checks protect database claim state but cannot cancel an already in-flight Kafka send. Kafka accepting a record is not the same as a consumer completing its business work. Future consumers should deduplicate by `eventId` and make processing safe to retry.

## 5. Notification Service consumer

Notification Service currently has one `@KafkaListener` in `QueueJoinedConsumer`. It reads the topic from `notification.kafka.queue-joined-topic` (default `queue-joined`) and uses consumer group `notification-service-group`. The key and value are both deserialized as strings, and `auto-offset-reset` is `earliest` for groups without an offset.

The listener receives a `ConsumerRecord<String, String>` and logs the topic, partition, offset, key, and full raw value. It does not parse the value as JSON, validate the Queue Service envelope, filter event types, send email, persist a notification, or deduplicate records. It has no application-specific retry or dead-letter handling configured.

Queue Service publishes to `queue-events`, not `queue-joined`, so the listener does not currently consume Queue Service events. The fact that the local initializer creates both topics does not connect them. There is no end-to-end notification delivery in the current implementation.

## 6. Delivery guarantees and idempotency

At-least-once means an event is retried until the publisher can record a successful broker acknowledgement in PostgreSQL, but a retry can repeat a message Kafka already accepted. The stable `eventId` lets a consumer recognize a repeated logical event. A consumer should persist its deduplication decision atomically with its own business effects so a restart cannot repeat a completed effect.

`publishedAt` records producer acknowledgement. It does not record that Notification Service—or any consumer—received or processed the event. The current Notification listener only logs records and has no deduplication state or business-processing acknowledgement.

## 7. Retention and cleanup

Kafka retention and PostgreSQL outbox cleanup are separate policies:

| Store | Current local/default policy | Meaning |
|---|---|---|
| Kafka `queue-events` | 7 days, explicitly set locally | How long the local broker retains topic records. Other local topics have no topic-specific retention in the initializer. |
| PostgreSQL `outbox_events` | Cleanup disabled by default; when enabled, 30 days after `publishedAt`, batch size 500, run interval `PT1H` | How long successfully published records remain in the Queue Service database. |

Outbox cleanup can be configured with `OUTBOX_CLEANUP_ENABLED`, `OUTBOX_CLEANUP_RETENTION`, `OUTBOX_CLEANUP_BATCH_SIZE`, and `OUTBOX_CLEANUP_INTERVAL`. Each scheduled invocation deletes at most one batch. A row is eligible only when `publishedAt` is non-null and older than the cutoff, and both `claimToken` and `claimExpiresAt` are null. The query uses `FOR UPDATE SKIP LOCKED`; locked rows can be handled on a later run. Unpublished events are never deleted, including events whose claim lease expired.

Deleting an eligible published outbox row does not change or extend Kafka retention. Conversely, Kafka expiring a record does not delete the PostgreSQL row. The 30-day database retention and seven-day local topic retention are defaults for different stores, not a guarantee that consumers can replay all historical events from Kafka.

## 8. Future Queue-to-Notification integration

The following work is planned; none is implemented as a complete consumer path today:

1. Align Notification Service's subscription with `queue-events` and use the correct internal broker address when it runs in Compose (`kafka:19092`).
2. Agree on the envelope and event types to handle; parse and validate them instead of treating values as opaque strings.
3. Define notification-specific behavior and required data. Do not access Queue Service's PostgreSQL database directly; use the event contract or a deliberately designed service API.
4. Add durable consumer idempotency keyed by `eventId` before triggering external effects.
5. Define application retry limits, failed-event handling, and a dead-letter or recovery process appropriate to email/provider failures.
6. Implement and test email-provider delivery, observability, and privacy-safe logging. The current consumer logs the complete record value, which must be reconsidered if payloads contain customer data.

Any consumer change must account for Queue Service's at-least-once delivery and not assume ordering between distinct aggregates.

## 9. Testing and troubleshooting

### Existing tests

- `OutboxEventPublisherKafkaIntegrationTest` starts PostgreSQL and a real `apache/kafka:4.1.0` Testcontainer. It creates a test topic, invokes the real publisher, consumes a message, verifies the key and envelope fields, and checks that `publishedAt` was saved after broker acknowledgement.
- `OutboxEventPublisherTest` uses mocked Kafka futures for deterministic send success/failure and database acknowledgement ordering cases.
- PostgreSQL-backed outbox claim tests cover lease reclaim, stale claim tokens, and aggregate ordering with concurrent claimers.
- `OutboxEventCleanupIntegrationTest` verifies cleanup eligibility, batch limits, disabled behavior, expired claims, and locked-row skipping.

Container-backed tests require a working Docker runtime. The existing Kafka integration test creates a Kafka Testcontainer; it does not depend on Docker Compose Kafka.

### Local broker checks

From the repository root:

```powershell
docker compose ps kafka
docker compose logs --tail 100 kafka kafka-topic-init
```

Check the local Queue Service topic from inside the broker container:

```powershell
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --describe --topic queue-events
```

If local provisioning did not complete, the initializer can be rerun:

```powershell
docker compose run --rm kafka-topic-init
```

Use `localhost:9092` from host applications and `kafka:19092` from Compose containers. Queue Service requires the topic to be provisioned before starting in the local Compose setup. In the production overlay, the local initializer is disabled and deployment infrastructure must provision it separately. Notification Service currently subscribes to `queue-joined`, which is a topic mismatch rather than a Queue producer outage.
