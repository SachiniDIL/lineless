# Deployment guide

This guide describes the deployment configuration currently checked into the repository. Compose provides a local development stack and a limited production-oriented overlay; it does not define a complete production platform.

See the [project README](../README.md), [architecture design](../DESIGN.md), [development guide](development.md), [security and identity guide](security-and-identity.md), and [Kafka contracts](messaging/kafka-contracts.md).

## 1. Deployment overview

The base Compose file defines local infrastructure and application services. Only Auth and Queue Service currently have Dockerfiles. Compose also references missing Dockerfiles for API Gateway, Notification Service, and the frontend; the frontend directory is empty.

```mermaid
    flowchart LR
        Client[Browser or API client]
        subgraph Compose[Docker Compose: lineless-network]
            Auth[Auth Service :8083]
            Queue[Queue Service :8081]
            Gateway[Gateway :8080; no Dockerfile or routes]
            Notify[Notification; no Dockerfile or host port]
            Pg[(PostgreSQL 17)]
            Redis[(Redis 7)]
            Mailpit[Mailpit]
            Kafka[(Kafka 4.1.0)]
            Init[Kafka topic initializer]
        end
        Client -->|Current direct local access| Auth
        Client -->|Current direct local access| Queue
        Client -.->|Intended ingress, not implemented| Gateway
        Gateway -.-> Auth
        Gateway -.-> Queue
        Auth --> Pg
        Auth --> Redis
        Client -->|Local SMTP and web UI ports| Mailpit
        Queue --> Pg
        Queue -->|queue-events| Kafka
        Init -->|Creates local topics| Kafka
        Kafka -->|queue-joined subscription| Notify
```

Auth and Queue can be built and run as containers. The Gateway application can run from its Maven project on the host, but is a scaffold without working routes or JWT validation. Notification can run on the host, but its current Kafka topic and Compose bootstrap configuration do not connect it to Queue events. The frontend is not implemented.

The intended public path is client to trusted ingress to API Gateway to services. Today Compose publishes Auth and Queue directly, and the Gateway does not proxy requests. The current mappings are not a secure public deployment boundary.

## 2. Docker and Compose

### Compose files

| File | Purpose |
|---|---|
| docker-compose.yml | Local infrastructure and application service definitions. |
| docker-compose.prod.yml | Overlay that selects production profiles, removes host-published ports, requires production configuration, and disables local topic initialization. It is not a complete production platform or external-service configuration. |

The overlay uses the Compose !override feature for Queue dependencies. The repository does not pin a minimum Compose version; the current configuration was checked with Docker Compose v5.5.0. Use a recent Compose v2+ CLI that supports !override.

### Services, images, ports, and health

| Service | Image or build | Local host ports | Health / status |
|---|---|---:|---|
| postgres | postgres:17 | 5432 | pg_isready; creates auth_db and queue_db during initial data-directory setup. |
| redis | redis:7 | 6380 to container 6379 | Auth rate-limit storage; password-protected; health check. |
| mailpit | axllent/mailpit:latest | 1025, 8025 | Local SMTP and web UI; no Compose health check. |
| kafka | apache/kafka:4.1.0 | 9092 | Local combined KRaft broker/controller; health check. |
| kafka-topic-init | apache/kafka:4.1.0 | None | Waits for Kafka health, provisions topics, then exits. |
| auth-service | backend/auth-service/Dockerfile | 8083 | Java 21 image; Compose readiness check. |
| queue-service | backend/queue-service/Dockerfile | 8081 | Java 21 non-root image; readiness check. |
| notification-service | Build references missing Dockerfile | None | Not buildable through current Compose configuration. |
| api-gateway | Build references missing Dockerfile | 8080 mapping defined | Not buildable; routes are not implemented. |
| frontend | Build references missing Dockerfile; directory empty | 3000 mapping defined | Not implemented/buildable here. |

Services attach to the lineless-network bridge network and address one another by Compose service name. Named volumes are postgres_data, redis_data, and kafka_data. Auth and Queue have separate databases on the local PostgreSQL server; services must retain ownership of their own data.

Base startup dependencies: Auth waits for healthy PostgreSQL and Redis. Queue waits for healthy PostgreSQL, Kafka to start, and kafka-topic-init to complete successfully; the initializer waits for Kafka health. These conditions govern startup, not ongoing availability. Notification only waits for Kafka to start. Mailpit, Notification, Gateway, and frontend have no health check in the current Compose setup.

Queue readiness is /actuator/health/readiness; its readiness group includes application readiness and PostgreSQL, but not Kafka. Liveness is independent of PostgreSQL and Kafka. Queue's Dockerfile and Compose check readiness. Auth's Compose check also calls its readiness URL.

### PowerShell commands

Run from the repository root. Make an ignored local environment file first:

    Copy-Item .env.example .env

KAFKA_CLUSTER_ID is required by the base Compose file and is present in the example. Create the JWT key files described below before starting Auth or Queue containers.

Start the available local infrastructure and containerized services:

    docker compose up -d --build postgres redis mailpit kafka auth-service queue-service

Compose starts the topic initializer as a Queue dependency. To start infrastructure and provision topics explicitly:

    docker compose up -d postgres redis mailpit kafka
    docker compose run --rm kafka-topic-init

Inspect status and logs:

    docker compose ps
    docker compose logs --tail 100 postgres redis kafka kafka-topic-init auth-service queue-service

Validate local Compose rendering without starting services:

    docker compose config --quiet

Validate the merged production configuration after supplying its required values through the environment or a protected deployment environment:

    docker compose -f docker-compose.yml -f docker-compose.prod.yml config --quiet

Stop containers while preserving local data:

    docker compose down

down removes containers and the network but preserves named volumes. Avoid docker compose down --volumes unless intentionally deleting PostgreSQL, Redis, and Kafka data. PostgreSQL initialization scripts run when its data directory is initialized, not on each start.

### Kafka listeners and provisioning

| Listener | Address | Intended client |
|---|---|---|
| Internal | kafka:19092 | Compose containers, Queue Service, and topic initializer. |
| External | localhost:9092 | Host applications and tools. |
| Controller | kafka:9093 | Kafka controller communication inside Compose. |

Listeners use plaintext locally. The initializer connects to kafka:19092. It creates queue-events with one partition, replication factor one, and seven-day retention, plus queue-joined, turn-called, and queue-completed. Queue publishes to queue-events; Notification subscribes to queue-joined. Notification's Compose bootstrap is kafka:9092, but the internal address is kafka:19092. Thus the current setup has both a topic mismatch and a container listener mismatch. See [Kafka contracts](messaging/kafka-contracts.md).

The production overlay disables the local initializer but still inherits the repository's Kafka container. It does not configure an external production broker. Production infrastructure must provision queue-events before Queue starts and choose appropriate partitions, replication, retention, authentication, encryption, and availability.

## 3. Service containerization

Only Auth and Queue have Dockerfiles. Both use Java 21 runtime images and run as the non-root lineless user. Queue uses the Maven Wrapper in its multi-stage build; Auth's build stage invokes Maven directly.

There are no Dockerfiles for Gateway or Notification, and frontend is empty. Their Compose build declarations and port mappings do not make them buildable. Therefore the full Compose application cannot currently be built from this repository. Gateway and Notification can be run from their Maven projects on the host, subject to the limitations above and in [development.md](development.md).

## 4. Environment configuration

### Local environment

.env.example is a template. Copy it to ignored .env and use local-only values. .env and infrastructure/secrets/ are ignored by Git; never commit credentials or keys.

| Variable | Purpose |
|---|---|
| KAFKA_CLUSTER_ID | Required by local Kafka. |
| POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_DB | PostgreSQL bootstrap values. Auth and Queue databases are separately created by the init script. |
| REDIS_PASSWORD | Local Redis password. |
| JWT_PRIVATE_KEY_PATH, JWT_PUBLIC_KEY_PATH | JWT key locations inside containers by default; host files are bind-mounted from infrastructure/secrets/. |
| JWT_ISSUER, JWT_AUDIENCE | JWT issuer/audience used by Auth and Queue. |
| GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, GOOGLE_JWK_SET_URI | Auth Google authentication configuration. |
| JWT_ACCESS_TOKEN_EXPIRATION, JWT_REFRESH_TOKEN_EXPIRATION | Auth token lifetimes in seconds, used by production configuration. |
| MAIL_HOST, MAIL_PORT, MAIL_USERNAME, MAIL_PASSWORD, MAIL_FROM | Production-style Auth mail configuration. Development properties use SMTP at localhost:1025. |
| APP_CORS_ALLOWED_ORIGINS, FRONTEND_BASE_URL | Auth CORS and generated-link configuration; required by the production overlay. |
| REFRESH_COOKIE_NAME, REFRESH_COOKIE_SAME_SITE | Auth refresh-cookie settings for production. |
| ADMIN_BOOTSTRAP_ENABLED, ADMIN_BOOTSTRAP_NAME, ADMIN_BOOTSTRAP_EMAIL, ADMIN_BOOTSTRAP_PASSWORD | Optional Auth platform-admin bootstrap; disabled by default. |
| NEXT_PUBLIC_API_URL | Example frontend setting; no frontend is implemented here. |

JWT path values in .env.example are container paths, not Windows host paths. Generate the ignored host files expected by Compose:

    New-Item -ItemType Directory -Force infrastructure/secrets
    openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out infrastructure/secrets/jwt-private.pem
    openssl pkey -in infrastructure/secrets/jwt-private.pem -pubout -out infrastructure/secrets/jwt-public.pem

Auth signs tokens with the private key; Auth and Queue verify them with the matching public key. Compose mounts the private key only into Auth and the public key into Auth, Queue, and the Gateway definition (Gateway does not use it yet). Keep the private key confidential. Deployment key injection and rotation must be handled outside the current Compose configuration.

### Development and production configuration

Base Compose selects the dev profile for Auth and Queue and uses local addresses. The overlay selects prod, removes published host ports, and requires values including database credentials, JWT issuer/audience, Google OAuth, Auth mail/CORS/frontend settings, and Redis credentials.

The overlay still uses the local Compose PostgreSQL, Redis, and Kafka services and their named volumes. It does not supply managed services, TLS, ingress, or secret-manager integration. The overlay alone should not be treated as production-ready.

## 5. Security and secrets

- Use a private JWT signing key only in Auth; other token validators need the public key. Key rotation is not automated in this repository.
- Use protected, distinct database credentials outside local development. Auth and Queue retain separate database ownership.
- Use real Google OAuth and email credentials only through protected deployment configuration; .env.example values are placeholders.
- Local Redis requires a password, but Compose has a development fallback. Production Redis access, availability, and persistence require deployment decisions.
- Local Kafka is plaintext and replication factor one. It is not a secure or durable production broker configuration.
- Compose bind-mounts keys from infrastructure/secrets/; this is not a production secret manager. Restrict access and do not bake secrets into images.
- Gateway routes and JWT validation are not implemented. Auth and Queue ports are directly published locally. Restrict direct service access when a real ingress is deployed.
- Auth rate limiting currently uses the direct servlet remote address. A future trusted proxy must strip untrusted forwarding headers and establish the client address. Do not trust arbitrary X-Forwarded-For.

See [security-and-identity.md](security-and-identity.md) for token, cookie, assignment, and trust-boundary details.

## 6. Health checks and observability

Queue exposes only Actuator health over HTTP and hides health details. Liveness is independent of PostgreSQL and Kafka; readiness includes application readiness and PostgreSQL but excludes Kafka. The image and Compose health checks call /actuator/health/readiness: 60-second start period, 10-second interval, 5-second timeout, and 10 retries.

Auth Compose checks /actuator/health/readiness. The Auth readiness probes are explicitly enabled in its prod profile, while base Compose selects dev; verify that the readiness URL is available in the local profile before relying on the Auth container health status. Auth also exposes health,info and configures health details as always; review and restrict management endpoint exposure and details for deployment. Mailpit, Notification, Gateway, and frontend lack usable health checks in the current Compose setup.

There is no checked-in centralized metrics, alerting, tracing, or log-aggregation deployment. Add operational monitoring appropriate to the target environment, and do not log tokens, credentials, private keys, or unnecessary customer data.

## 7. Production readiness checklist

These are deployment requirements or recommendations, not capabilities supplied by the current overlay:

- Provision PostgreSQL for Auth and Queue with separate service credentials, backups, restore tests, and migration monitoring.
- Provision Kafka securely and durably; create queue-events first and choose production partitions, replication, retention, TLS, and authentication.
- Provision protected Redis for Auth rate-limit state.
- Inject database credentials, JWT keys, OAuth credentials, and mail credentials through protected secrets handling; define key rotation and recovery.
- Configure TLS and trusted ingress. Restrict internal service ports and strip untrusted forwarding headers.
- Implement and containerize Gateway before treating it as the public entry point.
- Add container images and health checks for required components without Dockerfiles; decide whether frontend deployment is in scope.
- Configure a real email provider. Correct the Auth-container-to-Mailpit hostname issue if containerized local email is needed.
- Align Notification's subscription and bootstrap address with Queue's event contract; implement deduplication, retries, and actual delivery before claiming end-to-end notifications.
- Configure monitoring, alerts, log retention, graceful shutdown, and incident/recovery procedures.
- Validate the complete image set and rendered configuration in CI. Current CI covers Auth and Queue; Queue CI additionally builds and inspects its image and validates Compose rendering.

## 8. Current limitations and roadmap

### Verified current limitations

- Base Compose defines local PostgreSQL, Redis, Mailpit, Kafka, Auth, and Queue. Only Auth and Queue have Dockerfiles.
- Queue startup waits for healthy PostgreSQL and successful local topic initialization. The production overlay disables that initializer but offers no production broker provisioning.
- The overlay removes host ports and requires environment values but still uses local Compose infrastructure.
- Containerized Auth development SMTP points to localhost:1025, which is the Auth container itself rather than Mailpit.
- Notification's Compose broker address is kafka:9092 rather than the internal kafka:19092, and its queue-joined subscription differs from Queue's queue-events producer topic.
- Gateway has no routes or JWT validation, and local Compose publishes Auth and Queue directly.
- Centralized monitoring is not configured.

### Not determined by repository files

The repository does not specify a deployment platform, public hostname, production network topology, external database or broker, certificate authority, secret manager, backup provider, scaling policy, or release/rollback mechanism. These require decisions for the target environment; this guide assumes none.

