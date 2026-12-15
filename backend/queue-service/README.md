# Queue Service

## Service overview

Queue Service owns LineLess business, queue, session, customer-entry, administrator-assignment, audit, and outbox data. It is a Spring Boot 4.1.2 service using Java 21, Spring Security, JPA, Flyway, PostgreSQL, and Spring for Apache Kafka. Its HTTP port is `8081`. PostgreSQL is the source of truth; Kafka carries committed events to other services.

For repository-wide setup, see the [root README](../../README.md), [architecture design](../../DESIGN.md), and [local development guide](../../docs/development.md). Auth Service currently issues only `USER` and `ADMIN` JWT roles; planned administrator roles are described below as future integration work.

## Domain model and rules

- A **Business** owns queues and has a configured timezone. All businesses are public in the current version. The API retains an `isPublic` field for compatibility, but create and update operations persist `true`.
- A **Queue** belongs to one business and holds its capacity, ticket prefix, average service-time estimate, and active flag.
- A **QueueSession** belongs to one queue and has a business calendar date, scheduled start instant, capacity snapshot, ticket counter, lifecycle status, and optional cancellation reason. Statuses are `OPEN`, `PAUSED`, `CLOSED`, and `CANCELLED`.
- A **QueueEntry** belongs to a session and identifies a customer by the Auth Service user UUID. Its states are `WAITING`, `CALLED`, `COMPLETED`, `SKIPPED`, `LEFT`, and `CANCELLED`.
- **QueueOperation** and **SessionOperation** retain audit history. **Administrator assignments** are scoped to a business or queue and retain revoked records.

A queue may have multiple sessions on the same date. Migration V6 replaces the earlier `(queue_id, session_date)` unique rule with uniqueness on `(queue_id, scheduled_start_at)`: a queue cannot have two sessions with the exact same scheduled instant, but different start times and overlapping sessions are allowed. Session creation also checks that the instant falls on the supplied date in the business timezone, the date is not in the past, and the queue is active.

Customers can join any open session while it has capacity. A customer may have only one active (`WAITING` or `CALLED`) entry in a session. A session cannot be closed while such entries remain. Cancellation changes active entries to `CANCELLED`; completed, skipped, left, or already-cancelled entries are not changed by that operation.

## API reference

All paths below are rooted at `/api/v1`. Unless marked public or `USER`-only, endpoints require a valid bearer JWT. Authentication is enforced by the resource-server filter; sensitive administrative operations also check permissions in the service layer. Assignment list endpoints include revoked history only when `?includeRevoked=true` is provided.

| Method and path | Purpose and access | Request / response |
|---|---|---|
| `POST /businesses` | Create a business; `ADMIN` only | JSON business fields `name`, `description`, `category`, `address`, `phone`, `timezone`, `isPublic`; returns `201 BusinessResponse`. `isPublic` is always stored as true. |
| `GET /businesses/public` | Public business discovery; anonymous | Returns a list of `BusinessResponse`. |
| `GET /businesses/mine` | List businesses assigned to the current Business Admin; authenticated | Returns businesses with an active Business Admin assignment for the JWT subject. |
| `GET /businesses/{businessId}` | Get a public business; anonymous | Returns `BusinessResponse`; missing ID returns not found. |
| `PUT /businesses/{businessId}` | Update business; authenticated Business Admin with active assignment | Business fields as above; returns `BusinessResponse`. |
| `DELETE /businesses/{businessId}` | Delete business; `ADMIN` only | Returns `204`; business deletion conflicts with queues or administrator-assignment history. |
| `POST /businesses/{businessId}/business-admin-assignments` | Grant Business Admin; `ADMIN` only | JSON `{ "adminUserId": "<uuid>" }`; returns `201 AdministratorAssignmentResponse`. |
| `GET /businesses/{businessId}/business-admin-assignments` | List Business Admin assignments; `ADMIN` only | Returns assignment DTOs; active only by default, optional revoked history. |
| `DELETE /businesses/{businessId}/business-admin-assignments/{assignmentId}` | Revoke Business Admin assignment; `ADMIN` only | Returns `204`; historical row remains. |
| `POST /businesses/{businessId}/queue-admin-business-assignments` | Grant Queue Admin parent assignment; authenticated Business Admin assigned to business | JSON `{ "adminUserId": "<uuid>" }`; returns `201 AdministratorAssignmentResponse`. |
| `GET /businesses/{businessId}/queue-admin-business-assignments` | List Queue Admin parent assignments; assigned Business Admin | Returns assignment DTOs; supports `includeRevoked`. |
| `DELETE /businesses/{businessId}/queue-admin-business-assignments/{assignmentId}` | Revoke Queue Admin parent assignment; assigned Business Admin | Returns `204`; child and parent history is retained. |
| `POST /businesses/{businessId}/queues/{queueId}/queue-admin-assignments` | Assign a Queue Admin to a queue; assigned Business Admin | JSON `{ "adminUserId": "<uuid>" }`; requires the target's active parent assignment; returns `201 AdministratorAssignmentResponse`. |
| `GET /businesses/{businessId}/queue-admin-assignments` | List queue assignments for business; assigned Business Admin | Returns assignment DTOs; supports `includeRevoked`. |
| `DELETE /businesses/{businessId}/queues/{queueId}/queue-admin-assignments/{assignmentId}` | Revoke a queue assignment; assigned Business Admin | Returns `204`; assignment ID is checked against both business and queue. |
| `POST /businesses/{businessId}/queues` | Create queue; Business Admin assigned to business | JSON `name`, optional `description`/`ticketPrefix`, positive `maxCapacity` and `averageServiceTimeMinutes`, `isActive`; returns `201 QueueResponse`. |
| `GET /businesses/{businessId}/queues` | Public queue discovery | Returns queue summaries for the business. |
| `GET /businesses/{businessId}/queues/active` | List active queues visible to an administrator; authenticated | Business Admin gets active queues in the assigned business; Queue Admin gets only assigned active queues. `ADMIN` alone grants neither. |
| `PUT /queues/{queueId}` | Update queue; assigned Business Admin or Queue Admin for its queue | Queue fields as above; returns `QueueResponse`. |
| `POST /queues/{queueId}/activate` | Activate queue; assigned Business Admin or Queue Admin | Returns `204`. |
| `POST /queues/{queueId}/deactivate` | Deactivate queue; assigned Business Admin or Queue Admin | Returns `204`. |
| `DELETE /queues/{queueId}` | Delete queue; assigned Business Admin or Queue Admin | Returns `204`; sessions or assignment-history references prevent deletion. |
| `GET /queues/{queueId}/sessions` | Discover sessions; anonymous | Optional ISO dates `fromDate`, `toDate`; inactive queues are not discoverable. Returns aggregate occupancy and availability, not customer records. |
| `POST /queues/{queueId}/sessions` | Open a session; assigned Business Admin or Queue Admin for the queue | JSON `sessionDate` and ISO-8601 `scheduledStartAt`; returns `201 QueueSessionResponse`. |
| `POST /sessions/{sessionId}/pause` | Pause session; assigned administrator | Returns updated `QueueSessionResponse`; only an open session can be paused. |
| `POST /sessions/{sessionId}/resume` | Resume session; assigned administrator | Returns updated response; only a paused session can be resumed. |
| `POST /sessions/{sessionId}/close` | Close session; assigned administrator | Returns updated response; rejects closure while waiting or called entries remain. |
| `POST /sessions/{sessionId}/cancel` | Cancel session and active entries; assigned administrator | JSON `{ "cancellationReason": "..." }`; returns updated session response. |
| `GET /sessions/{sessionId}/summary` | Public aggregate session summary | Returns status, capacity, active count, available spaces, and next ticket indicator; contains no individual customer data. |
| `GET /sessions/{sessionId}/entries/mine` | Read own session entries; `USER` role required | Returns only the authenticated customer's `MyQueueEntryResponse` records. |
| `POST /sessions/{sessionId}/entries` | Join an open session; any authenticated account | No body; returns `201 MyQueueEntryResponse`. Rejects a closed/paused session, duplicate active entry, or full capacity. |
| `POST /sessions/{sessionId}/entries/{entryId}/leave` | Leave own waiting entry; authenticated customer | No body; returns updated `MyQueueEntryResponse`. Ownership and `WAITING` state are checked. |
| `POST /sessions/{sessionId}/entries/call-next` | Call next waiting entry; assigned administrator | No body; returns `MyQueueEntryResponse`. Requires an open session after its scheduled start and no other called entry. |
| `POST /sessions/{sessionId}/entries/{entryId}/complete` | Complete called entry; assigned administrator | No body; returns updated entry response. |
| `POST /sessions/{sessionId}/entries/{entryId}/skip` | Skip called entry; assigned administrator | No body; returns updated entry response. |
| `POST /sessions/{sessionId}/entries/{entryId}/recall` | Recall skipped entry; assigned administrator | No body; returns updated entry response. |

Request validation errors use `400`; authentication/authorization failures use `401`/`403`; missing resources use `404`; state, capacity, and duplicate conflicts use `409`. Error bodies use `ApiErrorResponse` with timestamp, status, error, message, and field errors. Unexpected failures return a generic `500`; the server logs the exception with method, URI, and request ID.

## Authentication and authorization

Queue Service is an OAuth2 resource server. It verifies JWTs signed with RS256 against the configured RSA public key and validates issuer, audience, timestamps, and a canonical UUID subject. The subject becomes the authenticated user ID; callers cannot supply an alternate user ID to join, leave, or view their own history.

- **Platform Admin:** `ROLE_ADMIN` is required for creating/deleting businesses and managing Business Admin assignments. This role alone does not grant ordinary business or queue management.
- **Business Admin:** service authorization checks for an active assignment to the target business. The business creator field is provenance only.
- **Queue Admin:** service authorization checks an active parent assignment for the business plus an active child assignment for the exact queue. A Queue Admin cannot manage sibling queues.
- **Customer:** `/entries/mine` requires `ROLE_USER`; history and leave are scoped to the JWT subject. Joining itself allows any authenticated account, as configured by the current product rule.

Revocation is recorded in Queue Service PostgreSQL and is checked on protected operations, so subsequent requests no longer use revoked assignments. Assignment history is retained; re-granting creates a new row. Auth currently issues only `USER` and `ADMIN`. Adding `BUSINESS_ADMIN` and `QUEUE_ADMIN` capability roles to Auth/JWT is planned; those roles must not replace Queue Service's active assignment and resource-scope checks.

## Queue operations and concurrency

Joining runs in a database transaction. The service locks the target session row, verifies state, duplicate membership, and capacity, allocates the next ticket number, and persists the entry, `QueueOperation`, and `QUEUE_ENTRY_JOINED` outbox row in the same transaction. Concurrent joins to one session wait on that PostgreSQL lock and re-check capacity and duplicate membership after acquiring it. Unique indexes also protect ticket number/code uniqueness, one active entry per customer/session, and at most one `CALLED` entry per session.

Session creation locks the queue row and checks the exact scheduled start time; PostgreSQL's `(queue_id, scheduled_start_at)` unique constraint is the final duplicate guard. Lifecycle changes lock the session row. These boundaries keep state transitions and audit/outbox writes atomic. Migrations V1–V7 define the schema, assignment constraints and triggers, public-business data update, outbox claims, multi-session uniqueness, and cleanup index. Hibernate validates the Flyway-managed schema at startup rather than creating it.

## Kafka and transactional outbox

Domain changes and their outbox records commit together in PostgreSQL. A scheduled publisher claims pending records in batches using PostgreSQL `FOR UPDATE SKIP LOCKED`, claim tokens, and leases. It waits for Kafka producer acknowledgement before recording `publishedAt`; failed sends stay retryable, while expired claims can be reclaimed. Claim-token checks prevent a stale publisher from changing a newer claim. Claim selection prevents a later unpublished event for an aggregate from being selected before its earlier event. Events with different aggregates may progress independently.

The topic is `queue-events`. Each Kafka value is a JSON envelope with `eventId`, `eventType`, `aggregateType`, `aggregateId`, `occurredAt`, and `payload`; the record key is the aggregate UUID (`aggregateId`). Queue-entry events use `QueueEntry` and entry ID aggregates; session lifecycle events use `QueueSession` and session ID aggregates. Session cancellation emits one `QUEUE_SESSION_CANCELLED` event and one `QUEUE_ENTRY_CANCELLED` event for each entry changed from `WAITING` or `CALLED` to `CANCELLED`. Consumers must not assume ordering across session and entry aggregates.

Delivery is **at least once**, not exactly once. If Kafka acknowledges a message but PostgreSQL cannot store the published marker, retry may deliver the same logical event again. Consumers should deduplicate using stable `eventId`. The current Notification Service listens to `queue-joined`, not `queue-events`, and only logs records; end-to-end notifications are not working yet.

Local Compose provisions `queue-events` with one partition, replication factor 1, and seven-day retention. Production must provision the topic before Queue Service starts and choose partition, replication, retention, security, and availability settings suitable for the deployment. Outbox cleanup is separate from Kafka retention: it is disabled by default and, when enabled, removes only published, unclaimed database rows older than 30 days by default, in batches of 500. `publishedAt` means producer acknowledgement, not consumer processing acknowledgement.

## Configuration and local development

The default profile is `dev`; see the [development guide](../../docs/development.md) for Compose startup, local RSA key generation, host-run commands, ports, and troubleshooting. The dev profile uses PostgreSQL database `queue_db`, Kafka, and the local JWT public key. Compose supplies container hostnames and mounts `infrastructure/secrets/jwt-public.pem` read-only at `/run/secrets/jwt-public.pem`; host-run applications should set `JWT_PUBLIC_KEY_PATH` to the host file path. The matching private key is used by Auth Service and is not needed by Queue Service.

| Setting | Purpose / development default |
|---|---|
| `SPRING_PROFILES_ACTIVE` | Compose selects `dev`; `prod` uses required deployment configuration. |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` (or `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`) | PostgreSQL connection. Dev defaults to `jdbc:postgresql://localhost:5432/queue_db` and local development credentials. |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` (or `KAFKA_BOOTSTRAP_SERVERS`) | Kafka brokers; host dev default `localhost:9092`, Compose uses `kafka:19092`. |
| `JWT_PUBLIC_KEY_PATH` | Trusted RS256 public key file; default dev path is relative to the process working directory. Compose uses `/run/secrets/jwt-public.pem`. |
| `JWT_ISSUER`, `JWT_AUDIENCE` | JWT contract; development defaults are `https://lineless-auth` and `lineless-api`; production requires explicit values. |
| `OUTBOX_PUBLISHER_ENABLED`, `OUTBOX_POLL_INTERVAL`, `OUTBOX_BATCH_SIZE`, `OUTBOX_CLAIM_LEASE` | Publisher enablement and polling/claim settings; defaults are `true`, `1000` ms, `100`, and `PT5M`. |
| `OUTBOX_CLEANUP_ENABLED`, `OUTBOX_CLEANUP_RETENTION`, `OUTBOX_CLEANUP_BATCH_SIZE`, `OUTBOX_CLEANUP_INTERVAL` | Cleanup defaults to disabled, `P30D`, 500, and `PT1H`. Enable only with an intentional retention policy. |

From the repository root, the shared guide starts PostgreSQL/Kafka and provisions the local topic. To run Queue Service on the host in PowerShell after configuring local infrastructure and the public key:

```powershell
Set-Location backend/queue-service
$env:SPRING_DATASOURCE_USERNAME = 'lineless'
$env:SPRING_DATASOURCE_PASSWORD = 'change_me'
$env:SPRING_KAFKA_BOOTSTRAP_SERVERS = 'localhost:9092'
$env:JWT_PUBLIC_KEY_PATH = (Resolve-Path ..\..\infrastructure\secrets\jwt-public.pem).Path
$env:JWT_ISSUER = 'https://lineless-auth'
$env:JWT_AUDIENCE = 'lineless-api'
.\mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev
```

For a containerized local run, use `docker compose up -d --build queue-service` from the repository root; Compose waits for PostgreSQL health and successful local topic initialization. The production Compose overlay disables the local initializer and does not provision a production Kafka topic. Never commit local keys, `.env` files, or real credentials.

## Testing and CI

Tests use JUnit/Mockito for focused logic and PostgreSQL Testcontainers for persistence and database concurrency. The PostgreSQL container uses `postgres:17-alpine`; a real Kafka Testcontainer using `apache/kafka:4.1.0` verifies producer-to-broker publication and the persisted `publishedAt` marker. Test coverage also includes concurrent joins and session creation, transaction rollback, assignment authorization, and outbox cleanup. These container-backed tests require Docker; mocked publisher tests remain useful for deterministic send-failure behavior.

Run verification from this directory:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

The Maven Wrapper distribution is Maven 3.10.0. The Queue Service GitHub Actions workflow runs this verification on relevant changes, builds and inspects the Docker image, and renders local and merged production Compose configuration. It does not publish the image or deploy. Workflow configuration describes checks; it is not a claim that a particular revision passed them.

## Health and operations

Only Actuator health is exposed. Anonymous `GET /actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness` are permitted, and health details are hidden. Liveness reports process liveness and does not depend on PostgreSQL or Kafka. Readiness includes Spring readiness state and PostgreSQL database health; Kafka is intentionally excluded so a broker outage does not by itself make the application unready. The Docker image checks `/actuator/health/readiness` every 10 seconds with a 5-second timeout, 10 retries, and a 60-second start period.

Publisher and cleanup failures are logged without event payloads. Unexpected HTTP exceptions are logged with method, request URI, and request ID while clients receive a generic 500 message. Avoid enabling SQL or payload logging in environments that may contain customer data. Monitor database readiness, outbox backlog/age, Kafka send failures, and cleanup outcomes in deployment operations; no project-specific outbox metrics or alerting are currently configured.

## Current limitations and future work

- Auth JWTs do not yet contain `BUSINESS_ADMIN` or `QUEUE_ADMIN`; Queue Service assignment checks are implemented independently.
- API Gateway routing and JWT validation are not implemented, so local Queue Service can be reached directly on port 8081. Production ingress/network policy must restrict direct access as intended.
- Notification Service topic and behavior do not match this producer: it listens to `queue-joined` and logs records, rather than consuming `queue-events` or sending customer email.
- Queue Service does not use Redis. PostgreSQL owns queue state and concurrency control.
- Local Kafka has single-replica settings. Production Kafka security, durability, topic provisioning, monitoring, and capacity must be configured for the deployment.
- Outbox cleanup is opt-in. Published rows remain in PostgreSQL unless cleanup is enabled; unpublished events are never eligible for cleanup.
- The complete Compose application is not currently buildable from checked-in Dockerfiles; the Queue Service and Auth Service are the backend services with Dockerfiles.
