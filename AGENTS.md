# Instructions for AI coding agents

These instructions apply to the entire LineLess repository. Follow any more specific instructions in a subdirectory as well as these root rules.

## 1. Project overview

LineLess is a queue-management microservices project. The backend contains:

- **API Gateway:** Spring Cloud Gateway MVC scaffold; routing and JWT validation are not implemented.
- **Auth Service:** user identity and authentication, JWT issuance, refresh cookies, verification and recovery flows, and Redis/Bucket4j rate limiting for selected authentication flows.
- **Queue Service:** businesses, queues, sessions, customer entries, administrator assignments, PostgreSQL audit and domain state, and transactional outbox publishing to Kafka.
- **Notification Service:** currently consumes Kafka records from the configured queue-joined topic and logs them. Email delivery is not implemented.

The services use Java 21 and Spring Boot. Auth and Queue use PostgreSQL databases they own separately. Redis is used by Auth for rate-limit state. Queue publishes events through Kafka. See README.md and DESIGN.md for the repository overview and architecture; consult service READMEs for implementation details.

## 2. General development rules

- Inspect the relevant source, tests, configuration, migrations, and documentation before changing behavior. Verify assumptions in the current repository rather than relying on old summaries.
- Follow the existing architecture, package structure, naming, exception handling, and test conventions.
- Keep each service responsible for its own business logic and data. Do not query or write another service's database directly.
- Prefer the smallest simple, maintainable change. Avoid unnecessary dependencies, abstractions, infrastructure, and unrelated refactoring.
- Respect the user's requested scope. Do not reformat or change unrelated files.
- Use Java 21 and each service's checked-in Maven Wrapper. Use .mvnw.cmd on Windows and ./mvnw on Unix-like systems.
- Use .properties for configuration where that is the established service convention.
- Do not infer that a dependency, property, endpoint, route, or feature is active just because it is present in a POM or Compose file. Confirm that application code consumes it.

## 3. Security rules

- Never commit passwords, credentials, private keys, tokens, or other secrets. Never print or log them.
- Do not log JWTs, authorization headers, passwords, secrets, or unnecessary sensitive customer information.
- Preserve JWT signature, issuer, audience, timestamp, and subject validation. Do not accept client-supplied identity or role headers as proof of identity or permission.
- Auth currently issues USER and ADMIN roles. ADMIN is the platform-level role; it does not grant ordinary business or queue management access.
- BUSINESS_ADMIN and QUEUE_ADMIN are planned Auth Service roles and are not currently issued by Auth. Do not document or implement them as if they already exist.
- Queue Service owns administrator assignments. Business administration requires an active assignment to the target business. Queue administration requires an active parent business assignment and an active assignment to the target queue. Revoked assignments must not authorize access.
- Do not treat a role claim alone as sufficient authorization for a specific business or queue. Preserve service-layer scope checks and customer ownership checks.
- Do not weaken Auth or Queue security to make a controller, Gateway route, or test pass. Gateway routing and JWT validation are not implemented yet.

## 4. Database and transaction rules

- Keep database ownership service-specific. Auth owns Auth data; Queue owns Queue data. Do not add cross-service database access or shared foreign keys.
- Use Flyway migrations for schema changes. Do not edit an existing migration that may have been applied; add a new ordered migration.
- Preserve existing foreign keys, uniqueness rules, indexes, triggers, and concurrency protections unless the user explicitly approves a business-rule change.
- Keep related domain changes, audit records, and outbox events in the appropriate transaction.
- For queue/session/assignment changes, consider concurrent requests, lock order, rollback, and database constraint behavior. Do not rely only on sequential or mocked tests for database concurrency claims.
- Never run database writes, migrations, or destructive cleanup unless they are part of the user's explicit task and scope.

## 5. Kafka and event rules

- Follow docs/messaging/kafka-contracts.md and the event structures currently produced by Queue Service.
- Preserve Queue Service's transactional outbox: domain data and corresponding outbox rows must commit or roll back together.
- Delivery is at least once, not exactly once. Future consumers must handle retries and deduplicate using the stable eventId.
- Do not silently change topic names, event names, Kafka keys, envelope fields, or payload structures. Coordinate producer/consumer compatibility and update the event documentation when a contract changes.
- Do not assume Notification Service consumes Queue Service events: Queue currently publishes to queue-events, while Notification currently listens to queue-joined and logs records. Email delivery is not implemented.

## 6. Testing and verification

- Add or update tests for behavior changes, including relevant authorization, validation, failure, transaction, and compatibility cases.
- Run the narrowest relevant tests first, then broader verification when appropriate. Use the service Maven Wrapper and run commands from the service directory.
- Auth and Queue integration tests use Testcontainers; a working Docker Desktop or Docker Engine runtime is required for those tests.
- Never claim a test, build, image, or Compose validation passed unless it was actually run and passed. Report tests that could not run and why.
- Run git diff --check for changes. For a newly created untracked file, also inspect the file for trailing whitespace because git diff --check does not include untracked content.
- Review the final diff and changed-file list against the user's scope.

## 7. Documentation rules

Update the relevant documentation whenever a change affects:

- API routes, request/response behavior, validation, or status codes.
- Configuration, environment variables, profiles, or defaults.
- Database schema, constraints, or migrations.
- Authentication, authorization, cookies, CSRF, or rate limiting.
- Kafka topics, event envelopes, keys, payloads, consumer behavior, or delivery guarantees.
- Container builds, Compose behavior, health checks, or deployment operations.

Keep documentation aligned with current source and configuration. Label future plans and recommendations clearly; never present them as implemented behavior. Prefer linking to focused service and architecture documents instead of duplicating them.

## 8. Scope and Git rules

- Follow the exact scope and constraints supplied by the user. Ask before broadening scope if a concrete defect cannot be fixed within it.
- Preserve pre-existing user changes. Inspect git status and diffs before editing; do not overwrite unrelated work.
- Do not commit, push, merge, or rebase unless the user explicitly asks.
- At completion, report changed files, important implementation decisions, verification actually performed, and known limitations.

## 9. Service-specific guidance

- **API Gateway:** distinguish the current scaffold from planned routing, JWT validation, proxy trust, rate limiting, and Docker support. The existing context-load test does not prove these features.
- **Auth Service:** preserve JWT signing/validation, refresh-cookie behavior, CSRF protections, and existing Redis/Bucket4j authentication-specific rate limits.
- **Queue Service:** preserve active assignment-based authorization, customer ownership, PostgreSQL transaction and concurrency protections, and outbox publishing/claim/retry behavior.
- **Notification Service:** describe only the current Kafka consumer behavior. Do not assume it parses Queue events, deduplicates records, retries application processing, or sends email unless implementation is added and verified.

