# LineLess architecture

This document describes the implementation currently present in the repository. Items labelled **planned** or **not implemented** are not working capabilities yet.

## 1. System overview

LineLess provides queue and appointment-session management for businesses. Customers can discover businesses, join open queue sessions, and view their own entry information. Administrators can manage queues and sessions subject to platform permissions or active Queue Service assignments.

### Services

- **Auth Service** owns user accounts, authentication flows, JWT issuance, refresh-token handling, verification/reset flows, and authentication rate limiting.
- **Queue Service** owns business and queue data, queue sessions, customer entries, audit operations, administrator assignments, and the transactional outbox publisher.
- **API Gateway** is currently a Spring Cloud Gateway MVC scaffold. The repository has no configured routes or JWT validation in this application.
- **Notification Service** currently consumes records from the Kafka topic `queue-joined` and logs them. It does not process Queue Service's `queue-events` topic or send customer email.

### Current communication paths

Solid arrows below are implemented paths. Dashed arrows are intended Gateway paths that are not implemented.

```mermaid
flowchart LR
    Client[Client or local caller]
    Gateway[API Gateway scaffold]
    Auth[Auth Service]
    Queue[Queue Service]
    AuthDB[(PostgreSQL auth_db)]
    QueueDB[(PostgreSQL queue_db)]
    Redis[(Redis)]
    Kafka[(Kafka)]
    Notify[Notification Service]

    Client -->|Current local HTTP :8083| Auth
    Client -->|Current local HTTP :8081| Queue

    Client -.->|Planned ingress :8080| Gateway
    Gateway -.->|Planned route| Auth
    Gateway -.->|Planned route| Queue

    Auth --> AuthDB
    Auth -->|Authentication rate limits| Redis
    Queue --> QueueDB
    Queue -->|Transactional outbox, key = aggregateId| Kafka
    Kafka -->|Current listener: queue-joined only| Notify
```

Queue Service publishes to `queue-events`, while Notification Service listens to `queue-joined`. The Kafka topic initializer creates both topics, but topic creation does not connect the producer and consumer contracts. The dashed Gateway paths are not active routes.

## 2. Service boundaries and database ownership

| Component | Owns or uses | Does not own |
|---|---|---|
| Auth Service | `auth_db` in PostgreSQL; Redis for rate-limit state | Queue, session, entry, or administrator assignment records |
| Queue Service | `queue_db` in PostgreSQL; Kafka producer and outbox | User account records or Redis data |
| API Gateway | No database in the current implementation | User or queue domain data |
| Notification Service | Kafka consumer; no database is configured in the current implementation | Auth or Queue Service data |

Compose provisions `auth_db` and `queue_db` in one local PostgreSQL server, but they remain separate service-owned databases. Sharing a database server does not make cross-service queries or writes appropriate. Services should request information through an agreed API or event contract, not read another service's tables. User UUIDs used by Queue Service identify principals; the Queue database does not have cross-database foreign keys into Auth tables.

This separation lets each service evolve its schema and transactions independently. It also keeps authorization decisions with the service that owns the protected resource.

## 3. Authentication and authorization

### Current authentication

Auth Service authenticates users and signs access JWTs using its RSA private key. The current `UserRole` values and issued role claims are `USER` and `ADMIN`. Tokens include subject, issuer, audience, issued/expiry times, and a token ID. Auth Service and Queue Service validate signatures and standard claims using the trusted public key, along with the configured issuer and audience.

Auth Service keeps the private signing key. The public key is mounted for Queue Service verification. Compose also mounts it into the Gateway container, but the current Gateway does not consume it or validate tokens.

Queue Service obtains the authenticated user UUID from the validated token subject. Client-supplied user IDs, role headers, and business or queue IDs are not proof of permission. Resource IDs select the resource; Queue Service must still authorize the authenticated principal against its own state.

### Platform and assigned administrator permissions

Today:

- `ADMIN` is the Platform Admin role. It permits platform-level operations such as business creation/deletion and Business Admin assignment management.
- Business Admin and Queue Admin capabilities are **not currently Auth JWT roles**. Queue Service resolves them from active assignment records in `queue_db`.
- Business Admin access is scoped to a business with an active Business Admin assignment.
- Queue Admin access requires both an active parent business assignment and an active assignment to the specific queue.
- Revoked assignment records remain history and do not grant access. Creator identity does not confer administrator access.
- `ADMIN` alone does not grant normal business or queue management rights.
- Customer entry history and leave operations remain limited to the authenticated customer's own records.

### Planned role-claim change

The current requirement is to add `BUSINESS_ADMIN` and `QUEUE_ADMIN` roles to Auth Service and JWTs. Those roles should identify a capability the principal holds. They do **not** identify which business or queues the principal may manage. Queue Service must continue checking active assignments and target-resource scope on every administrative operation. Adding JWT roles must not replace or bypass those checks.

## 4. Queue Service architecture

Queue Service owns business, queue, session, entry, audit-operation, and administrator-assignment data. PostgreSQL is the source of truth. All businesses are currently public; the API's `isPublic` field is retained for compatibility, but current business behavior stores businesses as public.

A queue can have more than one session on a calendar date. The database prevents two sessions for the same queue with the exact same scheduled start instant; different start times on the same date are allowed, and overlapping sessions are currently allowed.

A customer joins a specific open session. The service checks session state, capacity, and duplicate active membership; it allocates a ticket number and records the entry, audit operation, and outbox event transactionally. PostgreSQL row locks and constraints protect concurrent operations, including ticket allocation and active-entry rules. Session lifecycle changes and administrator operations also use backend service authorization; controller matchers are not the only security boundary.

The API exposes aggregate session summaries and customer-owned entry history separately. Public summary data does not serve as a listing of individual customers' private entry records.

## 5. Kafka and event-driven communication

### Transactional outbox

When a Queue Service operation changes domain data, it saves the corresponding outbox event in the same PostgreSQL transaction. If that transaction rolls back, its domain changes, audit records, and outbox rows roll back together. A scheduled publisher claims pending rows in bounded batches, publishes them to Kafka, waits for broker acknowledgement, and then records `publishedAt`.

The current Queue Service topic is `queue-events`. Each JSON envelope contains:

- `eventId`
- `eventType`
- `aggregateType`
- `aggregateId`
- `occurredAt`
- `payload`

The Kafka record key is `aggregateId`. This keeps records for a given aggregate on the same partition. The publisher preserves ordering for events of the same aggregate; consumers must not assume ordering between different aggregates, such as a session and its individual entries.

Delivery is **at least once**, not exactly once. If Kafka acknowledges a record but PostgreSQL cannot save the published marker, the event can be sent again. Consumers should use the stable `eventId` for idempotency/deduplication. The current Notification logger does not implement deduplication or event processing.

### Topic and retention

Local Compose provisions `queue-events` with one partition, replication factor 1, and seven-day Kafka retention. These are single-broker development settings. In the production overlay, the local topic initializer is disabled; an actual deployment must provision the topic with suitable cluster-specific settings before starting Queue Service.

Queue Service also has a PostgreSQL outbox cleanup job. Cleanup is disabled by default; when enabled, it deletes published rows after the configured retention period (30 days by default) in bounded batches. Unpublished rows and rows with claim fields populated are retained. A producer `publishedAt` timestamp means Kafka acknowledged the send; it does not mean a consumer processed the event.

Kafka topic retention and PostgreSQL outbox cleanup are separate: topic retention controls how long the broker retains records, while outbox cleanup removes already-published database records.

### Notification integration status

Notification Service currently listens to `queue-joined`, not `queue-events`. Its consumer logs the received record and does not send email. Consequently, the current Queue Service outbox does not drive the current Notification listener, and end-to-end customer notification delivery is not implemented.

## 6. Security and trust boundaries

The intended external request path is client -> API Gateway -> service. That boundary is **planned**: the Gateway has no route or JWT validation configuration today. Local Compose publishes Auth Service on port 8083 and Queue Service on 8081 directly, as well as the Gateway mapping on 8080. The Gateway mapping cannot currently be used because the Gateway has no Dockerfile in the repository. Direct service access is therefore possible in local development. The production Compose overlay removes host-published ports, but deployment network controls still need to ensure that only intended ingress can reach services.

Auth signs JWTs with the private key. A service must validate the token signature, issuer, audience, expiry, and subject with the trusted public key before using its identity or authorities. A client must not be allowed to choose its identity or roles by sending headers such as `X-User-Id`, `X-Roles`, or arbitrary forwarded identity claims. If a trusted proxy is introduced, it must remove untrusted client-supplied identity headers and establish its own trusted values.

Queue Service continues to enforce assignment-based business and queue scope itself. Gateway authentication, once implemented, would be an additional perimeter check, not a replacement for service-level authorization.

Implemented protections include Queue Service JWT validation, role checks for platform operations, assignment scope checks, and customer ownership checks. Production key distribution, broker authentication/encryption, ingress restrictions, and secret management are deployment responsibilities and are not fully supplied by the local Compose configuration.

## 7. Failure handling and consistency

- **Kafka unavailable or send fails:** the outbox event remains unpublished. The publisher releases the claim when possible; otherwise, its lease expiry makes it eligible for later reclaim and retry.
- **Process stops while holding a claim:** claim leases allow another publisher cycle or instance to reclaim expired work.
- **Kafka acknowledges but database marking fails:** the event may be published again after retry. This is expected at-least-once behavior; stable event IDs enable consumer idempotency.
- **Domain operation fails:** domain writes, audit operations, and outbox records in the same transaction roll back together.
- **Concurrent joins and lifecycle changes:** Queue Service uses PostgreSQL transactions, locks, and database uniqueness constraints to coordinate capacity, ticket numbers, and valid active-entry states. PostgreSQL remains authoritative; Kafka is an event-delivery mechanism, not the domain database.

No part of this design provides exactly-once delivery. Consumers must make event handling safe to repeat.

## 8. Current limitations and future integration

### Verified current limitations

- API Gateway routing and JWT validation are not implemented.
- Auth currently issues only `USER` and `ADMIN`; the planned administrator roles are not yet present in Auth tokens.
- Queue Service publishes `queue-events`, while Notification listens to `queue-joined`; the contracts do not match.
- Notification currently logs records and does not send customer email.
- The repository's `frontend/` directory is empty.
- Docker Compose references frontend, Gateway, and Notification build contexts, but those components currently lack Dockerfiles. The complete Compose application cannot be built from the checked-in configuration as-is.
- Auth's development profile sets SMTP host to `localhost:1025`. Inside the Auth container, that points back to Auth rather than the Mailpit container; Compose does not currently override it to the Mailpit service name.
- The production Compose overlay still inherits the local single-broker Kafka service configuration and disables the local topic initializer. It is not a complete production Kafka deployment or a substitute for production security, durability, monitoring, and network policy.

### Planned work

- Implement Gateway routes and JWT validation, keeping service-level validation and authorization.
- Add the `BUSINESS_ADMIN` and `QUEUE_ADMIN` roles to Auth and JWTs while retaining Queue Service assignments as the source of resource scope.
- Align the Notification consumer with the Queue Service event contract, add idempotent event handling, and implement the intended notification delivery.
- Complete frontend and container packaging where required.
- Define deployment-specific ingress, database, Kafka, secrets, health monitoring, and recovery configuration.

Update this document when service boundaries, identity claims, event contracts, or deployment behavior change. Keep implemented behavior distinct from planned work.
