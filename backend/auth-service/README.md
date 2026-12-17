# Auth Service

Auth Service owns LineLess account authentication and access-token issuance. It provides password and Google sign-in, refresh-token rotation, email verification, password reset, and rate limits for selected authentication flows.

For shared setup and Testcontainers instructions, see the [development guide](../../docs/development.md). For service boundaries and the current system design, see the root [README](../../README.md) and [DESIGN](../../DESIGN.md).

## 1. Service overview

Auth Service is the identity owner in LineLess. It stores accounts and authentication records in its own PostgreSQL database, signs access JWTs, and uses Redis for distributed rate-limit buckets. Queue Service validates Auth JWTs independently and owns its separate business/queue administrator assignment data.

| Item | Current configuration |
|---|---|
| Application | Spring Boot 4.1.2, Java 21 |
| Default HTTP port | `8083` |
| Local profile | `dev` (used by Compose; select explicitly for host runs) |
| PostgreSQL database | `auth_db` |
| Redis | Auth rate limiting |
| Local SMTP | Mailpit at `localhost:1025` for a host-run Auth process |

Auth Service does not own queue, session, entry, or administrator assignment records. Compose runs Auth and Queue databases on one PostgreSQL server, but they are separate databases.

## 2. Authentication features

### Registration and email verification

`POST /api/auth/register` accepts a name, email, and password. The email is normalized, the password is BCrypt-hashed, and a new account is created with role `USER` and an unverified email. Auth sends a verification link containing a one-time token; the token is stored as a hash and expires after 15 minutes. The endpoint returns `202 Accepted`. An already-registered email receives the same accepted response so account existence is not disclosed.

`POST /api/auth/verify-email` consumes a valid, unused verification token. Login requires an active account with verified email.

`POST /api/auth/resend-verification` accepts an email. Its response uses a generic message whether or not an unverified account exists.

### Login and logout

`POST /api/auth/login` checks credentials, account status, and email verification. A successful response includes a short-lived access JWT and sets a refresh-token cookie. Passwords are checked against BCrypt hashes; raw passwords are not stored.

`POST /api/auth/logout` revokes the refresh token in the cookie and clears that cookie. There is no access-token blacklist in the current implementation, so an already-issued access JWT remains valid until its expiry.

### Google authentication

`POST /api/auth/google` accepts a Google ID token. Auth validates the token's signature using Google's configured JWK set, issuer, audience, and standard time claims. A successful Google identity is linked to or creates a verified `USER` account, then returns the normal Auth response and refresh cookie. Google credentials are optional for other local flows.

### Access and refresh tokens

Login and Google login return a LineLess access token. Refresh tokens are random, opaque values; Auth stores their SHA-256 hashes in PostgreSQL and sends the raw value only in a cookie. `POST /api/auth/refresh` rotates the refresh token and returns a replacement access token and cookie. Reuse of a revoked token is detected and revokes active tokens in that token family.

The access-token lifetime is 900 seconds (15 minutes) by default. The refresh-token lifetime is 604800 seconds (7 days) by default. Production properties allow these lifetimes to be set through environment variables. Password reset revokes the user's active refresh sessions; access tokens already issued are not immediately revoked.

### Password reset

`POST /api/auth/forgot-password` accepts an email and requests a reset link. The response is the same for missing/inactive accounts as for accounts that receive a link. Reset tokens are stored as hashes, expire after 15 minutes, and can be used once.

`POST /api/auth/reset-password` accepts the reset token and a new password. The password must be 8–72 characters and contain at least one uppercase letter, one lowercase letter, and one digit. A successful reset updates the password hash, marks the token used, and revokes active refresh sessions.

### CSRF protection

CSRF protection remains enabled for state-changing HTTP methods, including the public authentication POST endpoints. Browser clients first call `GET /api/auth/csrf`; Auth returns a JSON `token` and an `XSRF-TOKEN` cookie. Send the token in the `X-XSRF-TOKEN` header with state-changing requests. The CSRF cookie is intentionally readable by browser code; the refresh-token cookie is HttpOnly.

## 3. API reference

The authentication endpoints below do not require a bearer access token. Browser clients still need a valid CSRF token for state-changing requests. Request DTO validation applies to the JSON fields listed.

| Method and path | Purpose | Authentication | Request | Success response |
|---|---|---|---|---|
| `POST /api/auth/register` | Create a user and send verification email | No bearer token; CSRF applies to browser POST | JSON: `name`, `email`, `password` | `202 Accepted`, empty body |
| `POST /api/auth/login` | Authenticate with email/password | No bearer token; CSRF applies | JSON: `email`, `password` | `200 OK`, `AuthResponse`; sets refresh cookie |
| `POST /api/auth/google` | Authenticate with Google ID token | No bearer token; CSRF applies | JSON: `idToken` | `200 OK`, `AuthResponse`; sets refresh cookie |
| `POST /api/auth/refresh` | Rotate refresh token and issue a new access token | No bearer token; refresh cookie required | No JSON body; reads refresh cookie | `200 OK`, `AuthResponse`; replaces refresh cookie |
| `POST /api/auth/logout` | Revoke refresh token and clear cookie | No bearer token; refresh cookie is used if present | No JSON body | `204 No Content`; clears refresh cookie |
| `POST /api/auth/verify-email` | Verify an email address | No bearer token; CSRF applies | JSON: `token` | `200 OK`, empty body |
| `POST /api/auth/resend-verification` | Request a new verification email | No bearer token; CSRF applies | JSON: `email` | `200 OK`, JSON `message` |
| `POST /api/auth/forgot-password` | Request a password-reset link | No bearer token; CSRF applies | JSON: `email` | `200 OK`, empty body |
| `POST /api/auth/reset-password` | Set a new password with a reset token | No bearer token; CSRF applies | JSON: `token`, `newPassword` | `204 No Content` |
| `GET /api/auth/csrf` | Obtain a CSRF token | Public | No body | `200 OK`, JSON `token`; sets `XSRF-TOKEN` cookie |

`AuthResponse` contains `accessToken`, `tokenType`, `expiresIn`, and `user`. The `user` object contains `id`, `name`, `email`, and `roles` (a sorted list of role names). Error responses use the `timestamp`, `status`, `error`, and `message` fields. Rate limit rejection is `429 Too Many Requests`; Redis rate-limit infrastructure failure is `503 Service Unavailable`.

The application also exposes `GET /actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`, and `/actuator/info` without authentication. Only health and info are exposed by the configured actuator exposure setting. Health details are `always` in the base configuration and `when-authorized` in the production profile.

The `dev` and `prod` profiles enable liveness and readiness probes. Liveness includes only `livenessState`, so database and Redis availability do not make the process appear dead. Readiness includes `readinessState`, PostgreSQL (`db`), and Redis (`redis`), because Auth needs both dependencies to serve its normal requests.

## 4. JWT and security

### Signing and validation

Auth signs access JWTs using its RSA private key. The current signing configuration produces RS256 tokens. Auth retains the private key; Queue Service validates tokens using the corresponding trusted public key. The Gateway currently has no JWT validation implementation.

Tokens contain:

- `sub`: user UUID.
- `iss`: configured issuer.
- `aud`: configured API audience.
- `iat` and `exp`: issue and expiry timestamps.
- `jti`: token identifier.
- `roles`: sorted list of current account role names.

Issuer, audience, signature, and standard time claims are validated by the JWT decoder. Queue Service performs its own token validation and must not rely on the Gateway as its only security layer.

### Roles and authorization boundary

The `UserRole` enum defines `USER`, `ADMIN`, `BUSINESS_ADMIN`, and `QUEUE_ADMIN`, persisted as multi-role assignments in `user_roles`. `ADMIN` is the platform-level role. Public registration and Google authentication grant only `USER`.

Platform administrators can manage privileged global roles through `PUT` and `DELETE /api/auth/admin/users/{userId}/roles`, with JSON body `{"role":"ADMIN"}`, `{"role":"BUSINESS_ADMIN"}`, or `{"role":"QUEUE_ADMIN"}`. These endpoints require a bearer token with `ROLE_ADMIN`; `USER` is not a manageable role. Both operations return `204 No Content`; unknown users return `404`, and invalid roles return `400`. Duplicate grants and revoking an unassigned role are safe no-ops. Newly issued login and refresh responses load current role assignments. These global roles do not define business or queue scope; Queue Service must continue checking its own active assignments.

Adding those role claims will identify administrator capabilities, not their resource scope. Queue Service must continue checking its own active Business Admin or Queue Admin assignments for the requested business and queue. A role claim alone must not grant access to all businesses or queues.

### Passwords and refresh cookie

Passwords are encoded with BCrypt. Refresh tokens are hashed in PostgreSQL and rotated on use. The refresh cookie defaults to name `lineless_refresh`, path `/api/auth`, `HttpOnly`, and `SameSite=Lax`. It has a `Secure` flag in production and is not marked Secure in the local development profile. Its max age matches the configured refresh-token lifetime.

## 5. Rate limiting

Rate limits use Bucket4j token buckets stored in Redis. Buckets are shared across Auth Service instances that use the same Redis. These are greedy refill periods, not fixed calendar windows. Email keys use trimmed, lowercase email before hashing; email and IP values are SHA-256 hashed in Redis key names.

| Endpoint | Per-email bucket | Per-IP bucket | When tokens are consumed |
|---|---|---|---|
| `POST /api/auth/login` | Capacity 5; refill over 15 minutes | Capacity 20; refill over 15 minutes | Failed credential attempts consume tokens. A successful password check resets the email bucket; it does not reset the IP bucket. |
| `POST /api/auth/register` | Capacity 3; refill over 1 hour | Capacity 5; refill over 1 hour | Each registration request consumes from both buckets before account creation/existence handling. |
| `POST /api/auth/forgot-password` | Capacity 3; refill over 15 minutes | Capacity 10; refill over 1 hour | Each request consumes from both buckets, including requests for unknown/inactive accounts. |
| `POST /api/auth/resend-verification` | Capacity 3; refill over 15 minutes | Capacity 10; refill over 1 hour | Each request consumes from both buckets. |

Other authentication endpoints, including Google login, refresh, logout, email verification, and password reset submission, do not currently have these rate-limit checks.

Controllers currently obtain the IP with `HttpServletRequest.getRemoteAddr()`. They do not parse `Forwarded` or `X-Forwarded-For`. Behind a proxy, the limit therefore uses the address visible as the direct request peer unless trusted proxy integration is configured. Do not trust client-supplied forwarding headers as the source of identity.

If Redis/Bucket4j operations fail, Auth fails closed for the affected rate-limited operation and returns `503`; it does not switch to an in-memory limiter. Exceeding a bucket returns `429`. Bucket4j's Redis proxy is configured with a 2-second request timeout and CAS retries.

## 6. Database

Auth owns PostgreSQL database `auth_db`. In Compose, the PostgreSQL initialization script creates `auth_db` and `queue_db`; Auth connects only to `auth_db`. Flyway applies migrations from `classpath:db/migration`, and Hibernate validates the resulting schema rather than creating it.

Main tables and relationships:

- `users`: account profile, unique email, password hash when applicable, status, and email-verification state.
- `user_roles`: user-linked role assignments (`user_id`, `role`, optional `granted_by_user_id`, `created_at`) with composite primary key `(user_id, role)`.
- `user_identities`: external identity provider and subject linked to a user. Provider/subject and user/provider pairs are unique.
- `refresh_tokens`: user-linked hashed token, family, expiry, revocation, and rotation relationship. Token hash is unique; user and family indexes support lookups.
- `email_verification_tokens`: user-linked hashed one-time token, expiry, and usage time; token hash is unique and user ID indexed.
- `password_reset_tokens`: user-linked hashed one-time token, expiry, and usage time; token hash is unique and user ID indexed.

The seven Flyway migrations create users, add the legacy role column, add refresh tokens, add external identities, add email verification, add password-reset tokens, and migrate user roles to the `user_roles` table. Application code owns schema evolution through new migrations; do not edit migrations already applied to a database.

## 7. Configuration

Compose selects the `dev` profile. For host-run development, Auth's `application-dev.properties` imports the root `.env`; the shared [development guide](../../docs/development.md) explains local setup and host key paths. Production uses `application-prod.properties`, which requires deployment-provided database, JWT, Redis, CORS, mail, and frontend settings.

| Variable/property | Purpose and notes |
|---|---|
| `POSTGRES_USER`, `POSTGRES_PASSWORD` | Local Compose database credentials. The dev profile imports the root `.env`. |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Container/production JDBC configuration. Auth's database is `auth_db`. |
| `JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH` | RSA key locations. Compose paths are `/run/secrets/jwt-private.pem` and `/run/secrets/jwt-public.pem`; host-run processes need filesystem paths. Never commit private keys. |
| `JWT_ISSUER` | Development fallback is `https://lineless-auth`; production requires the configured issuer. |
| `JWT_AUDIENCE` | Development uses `lineless-api`; production reads this environment variable. |
| `JWT_ACCESS_TOKEN_EXPIRATION` | Production access-token lifetime in seconds; default 900. The current dev profile uses the base 900-second value. |
| `JWT_REFRESH_TOKEN_EXPIRATION` | Production refresh-token lifetime in seconds; default 604800. The dev profile uses 604800 seconds. |
| `SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT`, `SPRING_DATA_REDIS_PASSWORD` | Redis connection. Containers use service host `redis` and port 6379; host-run dev uses localhost port 6380. |
| `GOOGLE_CLIENT_ID`, `GOOGLE_JWK_SET_URI` | Google ID-token audience and signing-key endpoint. The JWK URI defaults to Google's public JWK endpoint. |
| `GOOGLE_CLIENT_SECRET` | Present in Compose and the production environment requirements, but the current Google ID-token validation code does not consume it. |
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM` | Production SMTP configuration. Dev profile uses unauthenticated Mailpit at localhost:1025. |
| `FRONTEND_BASE_URL` | Base used to construct verification and reset links. Dev profile uses `http://localhost:3000`. |
| `APP_CORS_ALLOWED_ORIGINS` | Allowed browser origins; dev defaults to localhost:3000. Production requires an explicit value. |
| `REFRESH_COOKIE_NAME`, `REFRESH_COOKIE_SAME_SITE` | Production cookie settings; defaults are `lineless_refresh` and `Lax`. Cookie path, HttpOnly, and Secure values are set by profile properties. |
| `ADMIN_BOOTSTRAP_ENABLED`, `ADMIN_BOOTSTRAP_NAME`, `ADMIN_BOOTSTRAP_EMAIL`, `ADMIN_BOOTSTRAP_PASSWORD` | Optional server-side creation of the initial verified `ADMIN` account. Disabled by default; bootstrap password configuration must meet its validation rules. |

The base application exposes `health` and `info`. Both `dev` and `prod` enable liveness and readiness groups: liveness checks only `livenessState`; readiness checks `readinessState`, PostgreSQL, and Redis. The production profile hides health details unless authorized. Local development currently sets health details to `always`.

### Known configuration limitations

- The development SMTP host is `localhost:1025`. This reaches Mailpit when Auth runs on the host, but points back to Auth when it runs in its Compose container. Compose does not currently override the host to `mailpit`, so containerized Auth email sending may fail.
- `.env.example` contains container key paths. Override them with host filesystem paths when starting Auth directly on the host.
- The dev profile fixes the JWT audience and token lifetimes to the application defaults; the corresponding environment variables are used by the production profile.
- The production Compose overlay requires `GOOGLE_CLIENT_SECRET`, although the current Google ID-token implementation uses the client ID, issuer, and JWK set rather than that secret.

## 8. Run and test

### Run locally

Start PostgreSQL, Redis, and Mailpit using the commands in the [development guide](../../docs/development.md), create the local RSA keys if needed, and ensure the root `.env` is configured. From the repository root, run Auth on the host with the `dev` profile:

```powershell
Set-Location backend/auth-service
$env:JWT_PRIVATE_KEY_PATH = (Resolve-Path ..\..\infrastructure\secrets\jwt-private.pem).Path
$env:JWT_PUBLIC_KEY_PATH = (Resolve-Path ..\..\infrastructure\secrets\jwt-public.pem).Path
.\mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev
```

The service listens on port 8083. Host-run Auth connects to PostgreSQL at localhost:5432, Redis at localhost:6380, and Mailpit at localhost:1025. The email links point to localhost:3000; the frontend is not implemented in this repository.

### Run tests

Each Auth test class that needs external infrastructure starts Testcontainers rather than using a developer's local database/Redis/mail service. Integration coverage uses PostgreSQL, Redis, and Mailpit containers; test configuration uses a test-only RSA key pair. A working Docker runtime is required for the full suite.

From `backend/auth-service` in PowerShell:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress clean verify
```

The tests cover controller/security behavior, JWT configuration, registration/login, Google authentication, refresh-token rotation, email verification, password reset, rate limiting, and PostgreSQL repository behavior. No test result is implied by this documentation.

### Docker and CI

The Auth Dockerfile builds with Maven and Java 21, then runs the executable JAR on the Java 21 Alpine JRE as non-root user `lineless`, exposing port 8083. Compose defines the Auth readiness health check and waits for PostgreSQL and Redis health before starting it.

`.github/workflows/auth-service-ci.yml` runs on pushes and pull requests affecting Auth Service or its workflow. It sets up Temurin Java 21, caches Maven dependencies, and runs `./mvnw --batch-mode --no-transfer-progress clean verify` on an Ubuntu runner with Docker available for Testcontainers. The workflow does not currently build or publish the Auth Docker image.

## 9. Current limitations and future work

### Verified current limitations

- Public registration and Google authentication assign only `USER`; role-management APIs and queue-admin invitations are not yet implemented.
- The current Google ID-token flow validates Google's token and uses the configured client ID, issuer, and JWK set; `GOOGLE_CLIENT_SECRET` is required by the production Compose overlay but is not used by that implementation.
- Rate limits do not cover Google login, refresh, logout, verification-token submission, or password-reset submission.
- Rate-limit client IP comes from the direct servlet remote address; forwarded-header trust is not configured.
- Containerized Auth's dev SMTP target is `localhost:1025`, not the Compose Mailpit service hostname.
- Access JWTs are not revoked immediately on logout or password reset; they expire according to their `exp` claim.
- The Auth CI workflow verifies Maven tests but does not build the Docker image.

### Planned

- Implement role-management APIs and queue-admin invitation flows for `BUSINESS_ADMIN` and `QUEUE_ADMIN` assignments. Queue Service must continue using active assignment records to determine the business and queue scope of any administrator action.
- Align local container SMTP configuration with the Mailpit service.
- Integrate Auth with the future API Gateway while keeping service-side JWT validation.
- Add CI image-build validation if required by the project workflow.

Update this document when Auth endpoints, claims, rate limits, configuration, or persistence behavior change.
