
# LineLess

A smart queue and waitlist management system built using
Spring Boot Microservices, Apache Kafka, Redis, PostgreSQL,
and Next.js.

## Overview

LineLess helps businesses manage customer queues digitally.

Customers can join queues using a QR code or a link,
receive a digital token, and track their waiting position
in real time.

Administrators can manage queues, call customers, skip
customers, and complete service sessions.

## Main Features

### Customer Features
- Register and log in.
- Sign in using Google.
- Discover available queues.
- Join a queue.
- Receive a digital token.
- Track live queue position.
- Receive notifications when their turn approaches.

### Admin Features
- Create and manage queues.
- View waiting customers.
- Call the next customer.
- Skip customers.
- Complete customer sessions.
- View queue statistics.

## Technology Stack

### Frontend
- Next.js
- React.js
- TypeScript
- Tailwind CSS

### Backend
- Java 21
- Spring Boot
- Spring Cloud Gateway
- Spring Security
- Spring Data JPA
- Spring Data Redis
- Spring for Apache Kafka

### Infrastructure
- PostgreSQL
- Redis
- Apache Kafka
- Docker
- AWS EC2

## Architecture

LineLess uses a microservices architecture.

The main services are:

1. Auth Service
   - User registration and authentication.
   - Google OAuth 2.0 / OpenID Connect.
   - JWT generation and refresh-token management.
   - Role-based authorization.

2. API Gateway
   - Single public entry point.
   - Request routing.
   - JWT validation.
   - CORS and request filtering.

3. Queue Service
   - Queue management.
   - Customer registration in queues.
   - Token allocation.
   - Redis-based live queue positions.
   - Kafka event publishing.

4. Notification Service
   - Kafka event consumption.
   - Customer email notifications.

## Project Structure

```text
lineless/
├── frontend/
├── backend/
│   ├── auth-service/
│   ├── api-gateway/
│   ├── queue-service/
│   └── notification-service/
├── infrastructure/
├── docs/
├── .github/
├── .gitignore
├── .dockerignore
├── .env.example
├── docker-compose.yml
└── docker-compose.prod.yml
```

## Getting Started

### Prerequisites

Install the following:

- Java 21
- Node.js
- npm
- Docker Desktop
- Git
- Maven (or use the Maven Wrapper)

### Clone the repository

```bash
git clone YOUR_REPOSITORY_URL
cd lineless
```

### Configure environment variables

Copy the example environment file:

```bash
cp .env.example .env
```

Update the values in `.env`.

### Start infrastructure and services

```bash
docker compose up -d --build
```

## Development

Each backend service can also be developed and run
independently using its own Spring Boot configuration.

The frontend communicates with the backend through
the API Gateway.

### Queue Service Kafka events

Local Docker Compose provisions the Queue Service transactional outbox topic
`queue-events` after Kafka passes its readiness check. The local topic uses one
partition, replication factor 1, and a retention period of 604800000 ms (7 days).
These settings are intended for the single-broker development environment and
are not a production availability configuration.

Queue Service publishes an event envelope with these fields:

- `eventId`: stable outbox event UUID.
- `eventType`: event name.
- `aggregateType`: aggregate kind.
- `aggregateId`: aggregate UUID.
- `occurredAt`: outbox event creation timestamp.
- `payload`: event-specific JSON data.

The Kafka message key is `aggregateId`, so events for an aggregate use the same
partition and retain their order. Delivery is at least once: an event can be
published again if Kafka acknowledges it but Queue Service cannot persist the
published marker in PostgreSQL. Consumers must deduplicate using `eventId`.

Queue Service's PostgreSQL outbox cleanup is disabled by default. When enabled,
it retains published events for 30 days after `publishedAt` and deletes them in
batches of 500 by default. Deployments enable and configure it with environment
variables, for example:

```properties
OUTBOX_CLEANUP_ENABLED=true
OUTBOX_CLEANUP_RETENTION=P30D
OUTBOX_CLEANUP_BATCH_SIZE=500
OUTBOX_CLEANUP_INTERVAL=PT1H
```

Unpublished events and events with either claim field populated are never
deleted. `publishedAt`
means Kafka acknowledged the producer send; it does not mean a consumer
processed the event. PostgreSQL outbox retention is separate from Kafka topic
retention and does not extend the broker's consumer replay window.

Session cancellation emits `QUEUE_SESSION_CANCELLED` for the session and one
`QUEUE_ENTRY_CANCELLED` event for each affected customer entry. The session and
entry events are created in the same database transaction as the cancellation.
Consumers deduplicate each event using `eventId` and must not rely on ordering
between the `QueueSession` aggregate and individual `QueueEntry` aggregates.

Production deployment must provision `queue-events` before starting Queue
Service, with partition count, replication factor, and retention suited to the
production cluster and consumer recovery requirements. The local topic
initializer is not the production provisioning mechanism. Production broker
security and endpoints must be supplied by the deployment environment; the
local single-broker settings should not be copied as production durability
settings.

## Production Deployment

Production deployment uses the additional Compose
configuration:

```bash
docker compose \
  -f docker-compose.yml \
  -f docker-compose.prod.yml \
  up -d --build
```

## Security

- Passwords are stored as secure hashes.
- JWTs use asymmetric RSA signing.
- The private signing key is only available to Auth Service.
- Public keys are used by services to verify JWTs.
- Refresh tokens are stored securely as hashes.
- Admin privileges are assigned through controlled provisioning.
- Secrets must never be committed to Git.

## Project Status

Under active development.

## License

To be decided.
