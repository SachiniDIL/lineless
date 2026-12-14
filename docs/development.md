# Local development guide

This guide describes the commands and configuration currently present in LineLess. Some Compose services are not buildable yet; the working local setup is narrower than the full service list.

See the root [README](../README.md) for the project summary and [DESIGN](../DESIGN.md) for service boundaries, identity rules, and event flows.

## 1. Prerequisites

### Required

- **Git** to clone or update the repository.
- **Docker Desktop with Docker Compose v2** on Windows or macOS, or Docker Engine plus the Compose plugin on Linux. Docker is needed for local infrastructure and Testcontainers integration tests.
- **Java 21** when running Maven projects directly on the host. All four backend Maven projects declare Java 21.
- A working Docker runtime for the Auth and Queue Service full test suites, which start PostgreSQL and other dependencies with Testcontainers.

### Optional

- **OpenSSL**, if the ignored local JWT key files need to be generated.
- A separate Maven installation is not required; each backend project includes `mvnw` and `mvnw.cmd`.
- Google OAuth credentials are only needed when exercising Google authentication.

Use a recent Docker Compose v2. The production overlay uses the Compose `!override` feature; the repository does not pin a minimum Compose version. Check your version with:

```powershell
docker compose version
```

The frontend directory is currently empty. Node.js and npm are not needed for the backend instructions here.

## 2. Clone and configure

Clone the repository using your repository URL, then open a PowerShell terminal at the repository root:

```powershell
git clone <repository-url>
Set-Location lineless
```

Copy the checked-in example to the ignored local environment file:

```powershell
Copy-Item .env.example .env
```

The base Compose file requires `KAFKA_CLUSTER_ID`; `.env.example` supplies it. The example also lists local PostgreSQL, Redis, JWT issuer/audience, Google, mail, and frontend settings. Its values are development examples. Change local passwords as appropriate, and never put production credentials in `.env.example` or commit `.env`.

Compose expects this local key pair:

- Private key: `infrastructure/secrets/jwt-private.pem`
- Public key: `infrastructure/secrets/jwt-public.pem`

Compose mounts them into containers at `/run/secrets/jwt-private.pem` and `/run/secrets/jwt-public.pem`. The private key is mounted only for Auth Service. The key files and directory are ignored by Git. If needed, generate a local pair from the repository root:

```powershell
New-Item -ItemType Directory -Force infrastructure/secrets
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out infrastructure/secrets/jwt-private.pem
openssl pkey -in infrastructure/secrets/jwt-private.pem -pubout -out infrastructure/secrets/jwt-public.pem
```

Keep the pair together and private. Do not commit either key. The `JWT_PRIVATE_KEY_PATH` and `JWT_PUBLIC_KEY_PATH` values in `.env.example` are **container paths**; host-run Auth needs host paths, as shown below.

Compose initializes the fixed database names `auth_db` and `queue_db` through `infrastructure/docker/postgres/init/01-create-databases.sql`. The `AUTH_DB` and `QUEUE_DB` entries in `.env.example` do not rename those databases.

## 3. Start local infrastructure and services

Run commands from the repository root.

### Start infrastructure only

```powershell
docker compose up -d postgres redis mailpit kafka
docker compose run --rm kafka-topic-init
```

The topic initializer waits for Kafka and creates the local topics, including Queue Service's `queue-events`. It can be run again.

### Start containerized services with Dockerfiles

Auth and Queue Service are the only backend services with Dockerfiles:

```powershell
docker compose up -d --build auth-service queue-service
```

Compose starts their declared dependencies, including PostgreSQL, Redis for Auth, Kafka, and the topic initializer. The full Compose application cannot currently be built: frontend, API Gateway, and Notification build definitions have no checked-in Dockerfiles, and `frontend/` is empty.

Auth's development profile points SMTP to `localhost:1025`. That works for host-run Auth, but in the Auth container localhost means the Auth container itself, not Mailpit. Compose does not override this host to `mailpit`, so containerized Auth email operations may fail.

### Check health and logs

```powershell
docker compose ps
docker compose logs --tail 100 postgres redis kafka auth-service queue-service
```

PostgreSQL, Redis, Kafka, Auth Service, and Queue Service have Compose health checks. The one-shot `kafka-topic-init` service exits after provisioning; an exited status is expected on success. Mailpit has no Compose health check.

Auth's `dev` profile enables Actuator liveness and readiness probes. Readiness checks Spring readiness state, PostgreSQL, and Redis; liveness checks only the application liveness state. The Compose Auth health check calls `/actuator/health/readiness` on port 8083.

To check the local Queue Service topic:

```powershell
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --describe --topic queue-events
```

### Host ports

| Component | Host port | Notes |
|---|---:|---|
| PostgreSQL | `5432` | Separate Auth and Queue databases on the local server. |
| Redis | `6380` | Auth rate limiting; container port is `6379`. |
| Kafka | `9092` | Host listener; Compose containers should use `kafka:19092`. |
| Auth Service | `8083` | When its container or host process is running. |
| Queue Service | `8081` | When its container or host process is running. |
| API Gateway | `8080` | Compose mapping exists, but it has no Dockerfile or routes. |
| Mailpit SMTP | `1025` | Host applications connect to `localhost:1025`. |
| Mailpit web UI | `8025` | Open http://localhost:8025. |
| Notification Service | none published | Host-run process uses `8084`; there is no Dockerfile. |

These are development mappings, not a hardened deployment boundary. Auth and Queue are directly published, and the Gateway is not yet a working ingress.

### Stop containers

```powershell
docker compose down
```

This removes containers and the Compose network but preserves the named PostgreSQL, Redis, and Kafka volumes. Do not add `-v` unless you intend to delete persisted local data.

## 4. Run services directly on the host

Start dependencies first with the infrastructure commands above. Do not run a service both as a container and as a host process at once; both would try to use the same host port.

### Auth Service

From the repository root, in a PowerShell terminal:

```powershell
Set-Location backend/auth-service
$env:JWT_PRIVATE_KEY_PATH = (Resolve-Path ..\..\infrastructure\secrets\jwt-private.pem).Path
$env:JWT_PUBLIC_KEY_PATH = (Resolve-Path ..\..\infrastructure\secrets\jwt-public.pem).Path
.\mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev
```

The `dev` profile uses PostgreSQL at `localhost:5432`, Redis at `localhost:6380`, and SMTP at `localhost:1025`. It imports the root `.env`, which supplies `POSTGRES_USER` and other local values. The key path overrides are needed because `.env.example` contains container paths. Auth listens on port `8083`.

### Queue Service

From a separate PowerShell terminal:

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

The username and password shown match `.env.example`; if you changed `POSTGRES_USER` or `POSTGRES_PASSWORD`, use those same local values here. Queue Service's development properties do not import the root `.env`. It uses `queue_db`, Kafka at `localhost:9092`, and port `8081` by default. Provision the Kafka topics before publishing outbox events.

### API Gateway

From `backend/api-gateway`, the Spring application scaffold can be launched with:

```powershell
.\mvnw.cmd spring-boot:run
```

It uses the default server port `8080`, but has no configured routes or JWT validation. Compose environment variables naming Auth and Queue URLs are not consumed by application code. Starting this scaffold does not provide an API proxy.

### Notification Service

From `backend/notification-service`, start Kafka first, then run:

```powershell
.\mvnw.cmd spring-boot:run
```

The current application listens on Kafka topic `queue-joined` and logs each record. It has no HTTP controller or database configuration. Queue Service publishes to `queue-events`, so this listener does not currently receive Queue Service outbox events. Host-run Notification uses `localhost:9092`. Compose currently sets `kafka:9092`, while the broker's internal listener is `kafka:19092`.

## 5. Run tests

Run a service's full Maven verification from its own directory. In PowerShell, use `mvnw.cmd`:

```powershell
Set-Location backend/auth-service
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

```powershell
Set-Location backend/queue-service
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

The API Gateway and Notification Service also have Maven Wrappers. Their current tests are Spring application-context smoke tests:

```powershell
Set-Location backend/api-gateway
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

```powershell
Set-Location backend/notification-service
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

Auth tests use Testcontainers for PostgreSQL, Redis, and Mailpit; Queue tests use PostgreSQL and Kafka containers. A working Docker runtime is required for those container-backed tests. Unit tests that do not start containers can run without Docker, but full `clean verify` may fail if Docker is unavailable. This guide does not claim that any suite has been run or passed.

The current GitHub Actions workflows verify Auth and Queue Service. They do not run Gateway or Notification Service CI.

## 6. Common development problems

### JWT key not found or unreadable

- Check that both files exist under `infrastructure/secrets/` and the public key matches the private key.
- Container paths are `/run/secrets/...`; host-run applications need host paths. The Auth instructions above set those paths explicitly.
- Check file permissions if Docker or Java cannot read the files. Never commit keys.

### PostgreSQL connection or database errors

- Check `docker compose ps` and `docker compose logs postgres`.
- From the host, connect to `localhost:5432`; from a Compose container, use `postgres:5432`.
- Auth connects to `auth_db`; Queue connects to `queue_db`. The init script creates them when PostgreSQL first initializes its data directory. If an existing volume predates them, inspect logs and database state rather than deleting the volume casually.
- For host-run Queue, make `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` match the PostgreSQL settings.

### Redis connection errors

Redis is used by Auth Service, not Queue Service. Host-run Auth uses `localhost:6380`; a container uses `redis:6379`. The password must match `REDIS_PASSWORD`. Check `docker compose ps redis` and `docker compose logs redis`.

### Kafka or topic errors

- Check `docker compose ps kafka` and `docker compose logs kafka`.
- The host listener is `localhost:9092`; the internal Compose listener is `kafka:19092`.
- Run `docker compose run --rm kafka-topic-init` and inspect its output if `queue-events` is missing. Queue Service depends on this one-shot initializer in the base Compose configuration.
- The production overlay disables the local initializer; it does not provision a production topic. Production infrastructure must create `queue-events` separately.
- Notification listens to `queue-joined`, not `queue-events`. Creating both topics does not resolve the producer/consumer mismatch.

### Mailpit connection errors

- Mailpit exposes SMTP on host port `1025` and its UI on `8025`.
- Host-run Auth's development profile uses `localhost:1025`, which reaches Compose Mailpit.
- Containerized Auth also uses `localhost:1025`, which points to itself. Compose does not set Auth's mail host to `mailpit`, so email operations may fail from the container.

### Docker Compose build or startup errors

- Run `docker compose version`; the production overlay uses `!override` and requires a Compose version that supports it.
- The full Compose application cannot currently build because the frontend, Gateway, and Notification build contexts have no Dockerfiles. Start only the available infrastructure and Auth/Queue containers as shown above.
- `docker compose ps` shows health status for services with health checks. Use `docker compose logs --tail 100 <service>` to investigate unhealthy containers.
- Avoid `docker compose down -v` unless you intend to erase named local data volumes.

## 7. Development workflow

1. Make changes within the owning service. Auth owns account and token issuance; Queue owns queue/session/entry and administrator assignment data. Do not access another service's database directly.
2. Add or update tests for behavior changes. For database, concurrency, and messaging behavior, follow existing Testcontainers conventions where appropriate.
3. Run focused tests first, then the affected service's full `clean verify`. Ensure Docker is available for container-backed tests.
4. Update the root README, this guide, DESIGN, or later service documentation when behavior, configuration, endpoint, event, or deployment details change. Keep implemented behavior distinct from planned work.
5. Keep secrets, local `.env`, JWT private keys, and credentials out of Git. Never commit or push unless explicitly requested.
