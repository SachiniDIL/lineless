# LineLess

LineLess is a microservices-based queue management project. It lets businesses publish queues and sessions, lets customers join open sessions and manage their own entries, and provides administrative controls for queue operations.

The backend is under active development. The status below reflects the code and local infrastructure currently in this repository.

## Project status

### Implemented

- **Auth Service:** user registration and login, Google authentication, RS256 JWT issuance, refresh-token handling, email verification, password reset, and Redis/Bucket4j rate limiting for selected authentication flows.
- **Queue Service:** business and queue management, queue sessions, customer entries, administrator assignments, scoped assignment-based authorization, PostgreSQL transaction and concurrency protections, and a transactional outbox publisher for Kafka.
- **Local infrastructure:** Docker Compose definitions for PostgreSQL, Redis, Kafka, Mailpit, and the backend applications.

### Partially implemented

- Queue Service publishes outbox events to Kafka, but Notification Service currently listens to a different topic. The services are not yet integrated for end-to-end notifications.
- Notification Service consumes records from `queue-joined` and logs them. It does not send customer email notifications.
- API Gateway is a Spring Cloud Gateway MVC scaffold. It does not yet contain working routes or JWT validation.
- The `frontend/` directory is currently empty; the frontend is not implemented in this repository.

### Planned

- Implement Gateway routing and JWT validation while retaining independent security checks in each service.
- Add `BUSINESS_ADMIN` and `QUEUE_ADMIN` capabilities to Auth Service and JWTs. Auth currently issues only `USER` and `ADMIN`. Under the target model, JWT roles identify capabilities while Queue Service assignment records continue to determine the businesses and queues those capabilities cover. An administrator role alone must not grant access to every business or queue.
- Connect Notification Service to the Queue Service event contract and implement notification delivery.

## Services

| Service | Current responsibility |
|---|---|
| **Auth Service** | Owns user authentication and identity. Issues and validates its token contract, manages refresh tokens, supports Google authentication, email verification and password reset, and applies authentication-specific rate limits using Redis and Bucket4j. |
| **Queue Service** | Owns businesses, queues, sessions, entries, audit operations, and administrator assignment records. Uses PostgreSQL for domain state and publishes transactional outbox events to Kafka. It does not use Redis. |
| **API Gateway** | Spring Cloud Gateway MVC application scaffold. Routing and JWT validation are not implemented yet. |
| **Notification Service** | Currently consumes records from `queue-joined` and logs them. It does not currently send email notifications. |

Auth currently places `USER` or `ADMIN` in JWT role claims. Queue Service checks its own active assignment records to scope Business Admin and Queue Admin access; creator identity does not grant administrator access. The planned role-claim change does not replace those assignment scope checks.

## Technology and infrastructure

- Java 21, Spring Boot, Spring Security, Spring Data JPA, and Spring for Apache Kafka.
- PostgreSQL is the source of truth for Auth and Queue Service data; each service has its own database schema/database.
- Redis is used by Auth Service for rate limiting. Queue Service does not use Redis for positions or other queue state.
- Docker Compose provides the local broker, databases, Redis, Mailpit, and service containers.

## Repository structure

```text
lineless/
|-- AGENTS.md
|-- backend/
|   |-- api-gateway/                 # README.md
|   |-- auth-service/                # README.md
|   |-- notification-service/        # README.md
|   `-- queue-service/               # README.md
|-- docs/
|   |-- messaging/
|   |   `-- kafka-contracts.md
|   |-- deployment.md
|   |-- development.md
|   `-- security-and-identity.md
|-- frontend/                        # currently empty
|-- infrastructure/
|   `-- docker/
|       |-- kafka/create-topics.sh
|       |-- postgres/init/01-create-databases.sql
|       `-- redis/redis.conf
|-- .github/workflows/
|   |-- auth-service-ci.yml
|   `-- queue-service-ci.yml
|-- .env.example
|-- docker-compose.yml
`-- docker-compose.prod.yml
```
## Local development

### Prerequisites

- Docker with the Docker Compose plugin (Compose v2).
- OpenSSL, if you need to generate the local JWT key pair.
- Java 21 if building or running a service outside Docker. Each Maven service includes a Maven Wrapper.

### Configure the environment and JWT keys

From the repository root, create `.env` from the checked-in example and adjust local values as needed:

```bash
cp .env.example .env
```

`KAFKA_CLUSTER_ID` is required by the Compose file; it is present in `.env.example`. The example also lists the PostgreSQL, Redis, JWT issuer/audience, Google, mail, and frontend settings. Google credentials are only needed to exercise Google authentication. Keep `.env` and private keys local; do not use example or development credentials for deployment.

Compose mounts these host files read-only into the containers:

- `infrastructure/secrets/jwt-private.pem` -> `/run/secrets/jwt-private.pem` (Auth Service only)
- `infrastructure/secrets/jwt-public.pem` -> `/run/secrets/jwt-public.pem` (mounted into Auth, Queue, and Gateway containers; Gateway does not currently use it)

The host `infrastructure/secrets/` directory and PEM files are ignored by Git. If the files are absent, generate a local RSA key pair from the repository root:

```powershell
New-Item -ItemType Directory -Force infrastructure/secrets
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out infrastructure/secrets/jwt-private.pem
openssl pkey -in infrastructure/secrets/jwt-private.pem -pubout -out infrastructure/secrets/jwt-public.pem
```

Do not commit these generated files. The public key must correspond to the private key.

### Start and stop the backend stack

The Compose file also defines frontend, API Gateway, and Notification containers, but the repository currently has no Dockerfiles for them (and `frontend/` is empty). The full Compose application therefore cannot currently be built as configured. Start the available backend services and infrastructure explicitly:

```bash
docker compose up -d --build postgres redis mailpit kafka auth-service queue-service
```

Queue Service waits for PostgreSQL and Kafka topic initialization; Compose starts the local topic initializer as its dependency. The initializer creates the local `queue-events` topic. The Auth Service development profile currently points SMTP to `localhost:1025`; from inside its container, that is not the Mailpit container, so local email delivery through Compose needs an SMTP host override or a configuration correction. Gateway and Notification are not included in this startup command because their Dockerfiles are absent.

Stop the containers without deleting persisted database, Redis, or Kafka volumes:

```bash
docker compose down
```

### Locally exposed ports

| Component | Host port(s) |
|---|---:|
| PostgreSQL | `5432` |
| Redis | `6380` (container port `6379`) |
| Kafka external listener | `9092` |
| Auth Service | `8083` |
| Queue Service | `8081` |
| API Gateway (Compose mapping; image build unavailable) | `8080` |
| Mailpit SMTP and web UI | `1025`, `8025` |
| Notification Service (no Dockerfile; not started by the command above) | no host port published |

These are Compose port mappings; the Gateway mapping is not usable until its image can be built. The Gateway is not yet a functioning single public entry point, and the Auth and Queue services are also published directly for local use. Do not treat this Compose setup as a hardened production deployment.

## Queue Service Kafka events

Local Docker Compose provisions the Queue Service transactional outbox topic `queue-events` after Kafka is healthy. The local topic has one partition, replication factor 1, and retention of 604800000 ms (7 days). These single-broker settings are for development, not production durability.

Queue Service publishes an envelope containing `eventId`, `eventType`, `aggregateType`, `aggregateId`, `occurredAt`, and `payload`. The Kafka key is `aggregateId`. Delivery is at least once: Kafka may accept an event before Queue Service records its published marker in PostgreSQL, so a retry can produce a duplicate. Consumers should deduplicate with `eventId`.

Queue Service creates the domain change and outbox record in the same transaction. Session cancellation emits `QUEUE_SESSION_CANCELLED` and one `QUEUE_ENTRY_CANCELLED` per affected entry in that transaction. Consumers should not rely on ordering between the session aggregate and individual entry aggregates.

Outbox cleanup is disabled by default. When enabled, it retains published events for 30 days after `publishedAt` and deletes in batches of 500 by default. Unpublished events and rows with claim fields populated are retained. `publishedAt` means the Kafka producer acknowledged the send; it does not mean a consumer processed the event. PostgreSQL outbox retention is separate from Kafka topic retention.

Notification Service currently listens to `queue-joined`, not `queue-events`, and only logs records. Therefore Queue Service events do not currently drive Notification Service, and no end-to-end customer notification is implemented. Production deployments must provision `queue-events` with suitable partition, replication, retention, and broker security settings before Queue Service starts; the local initializer is not the production provisioning mechanism.

## Verification

Auth and Queue Service have separate GitHub Actions workflows. Both use Java 21 and Maven Wrapper verification; Queue Service CI also builds and inspects its Docker image and validates Compose configuration. Testcontainers-based integration tests require a working Docker runtime.

For local Queue Service verification:

```bash
cd backend/queue-service
./mvnw --batch-mode --no-transfer-progress clean verify
```

For Auth Service verification:

```bash
cd backend/auth-service
./mvnw --batch-mode --no-transfer-progress clean verify
```

## Production Compose overlay

The overlay provides production-oriented settings, including required environment values, production profiles, no host-published application ports, and disabling of the local Kafka topic initializer. It does not make the current full Compose application buildable: API Gateway, Notification Service, and frontend have no Dockerfiles. Do not use an `up --build` command for the full stack until those images are provided. See [deployment.md](docs/deployment.md) for current limitations and deployment requirements.

Do not commit secrets, private keys, real credentials, or production environment files.

## License

To be decided.
