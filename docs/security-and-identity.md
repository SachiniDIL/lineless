# Security and Identity

This document describes security behavior verified in the current LineLess implementation. Planned controls are labelled separately. For service-level details, see the [Auth Service README](../backend/auth-service/README.md), [Queue Service README](../backend/queue-service/README.md), and [Notification Service README](../backend/notification-service/README.md). The [root README](../README.md) and [DESIGN](../DESIGN.md) describe the wider system.

## 1. Security overview

**Authentication** establishes which account is making a request. **Authorization** decides whether that account may perform the requested operation on the selected resource.

- **Auth Service** owns account identity, credentials, login flows, and JWT signing. It also validates bearer JWTs on protected Auth endpoints and manages refresh tokens and selected authentication rate limits.
- **Queue Service** independently validates JWTs and enforces platform permissions, customer ownership, and active business/queue assignment scope against its own PostgreSQL data.
- **Notification Service** currently consumes Kafka records and logs them; it has no HTTP security or authorization implementation for notification operations.
- **API Gateway** is intended to be the external entry point, but the current Spring Cloud Gateway MVC application has no working routes or JWT validation. It is not currently a security boundary.

Local Compose publishes Auth and Queue ports directly, so callers can reach those services without a Gateway. The production Compose overlay removes host-published service ports, but deployment networking still needs to enforce the intended ingress boundary.

## 2. JWT authentication

### Signing, validation, and keys

Auth Service signs access tokens using an RSA private key. The service's JWT tests verify the `RS256` algorithm. Auth keeps the private signing key; Queue Service loads the corresponding trusted public key and explicitly configures its decoder for RS256. The private key must never be copied to Queue Service, exposed to clients, or committed. Local keys are ignored by Git and Compose mounts the Auth private key only into Auth; Queue receives the public key.

Auth and Queue validate tokens independently. Their decoders check the configured issuer, audience, token timestamps/expiry, and signature. Queue additionally requires `sub` to be a canonical UUID and maps the `roles` claim to Spring authorities with the `ROLE_` prefix. A future Gateway check would be an extra perimeter control, not a replacement for service validation.

| Claim | Current Auth token value/use |
|---|---|
| `sub` | Account UUID; Queue uses it as the authenticated user identity. |
| `iss` | Configured JWT issuer. |
| `aud` | Configured API audience. |
| `iat` | Issued-at timestamp. |
| `exp` | Expiration timestamp. |
| `jti` | Random token identifier. |
| `roles` | Current account role list, presently `USER` or `ADMIN`. |

Auth's default access-token lifetime is **900 seconds (15 minutes)**. The default refresh-token lifetime is **604800 seconds (7 days)**. Production properties allow these lifetimes to be configured through environment variables. A signed access token remains usable until expiry unless its own validation fails; current logout and password-reset flows do not maintain an access-token blacklist.

JWT issuer/audience and key file paths come from service properties and environment variables. Local Compose mounts files at `/run/secrets/jwt-private.pem` and `/run/secrets/jwt-public.pem`; host-run processes use local file paths. Production must provide protected key material and matching issuer/audience configuration through deployment secret management. Never place real keys, tokens, passwords, or other secrets in documentation or Git.

## 3. Roles and permissions

Auth currently defines and issues only `USER` and `ADMIN`. `BUSINESS_ADMIN` and `QUEUE_ADMIN` are planned Auth/JWT roles and are **not implemented** today.

| Current or planned identity | Current permission meaning |
|---|---|
| `USER` | Normal authenticated account. The Queue Service customer-history endpoint requires this role; joining an open session accepts any authenticated account under the current product rule. |
| `ADMIN` | Platform Admin. Queue Service requires it for business creation/deletion and Business Admin assignment management. It does not automatically grant ordinary business or queue management. |
| `BUSINESS_ADMIN` (planned) | Intended capability to manage assigned businesses. Not currently issued by Auth. Queue Service assignment scope must still be checked. |
| `QUEUE_ADMIN` (planned) | Intended capability to manage assigned queues. Not currently issued by Auth. Queue Service must still require active parent and child assignments. |

A **role** describes a broad account capability. An **assignment** identifies the specific business or queue within which that capability applies. Neither a client-provided role header nor a resource UUID proves permission. Queue Service does not infer administrative authority from the business creator field.

## 4. Assignment-based authorization in Queue Service

Queue Service is authoritative for administrator assignment records; Auth and Queue do not share tables or database foreign keys. The authenticated actor UUID is obtained from the validated JWT subject. For protected operations, Queue Service checks the current assignment state for the target resource:

- A Business Admin operation requires an active Business Admin assignment to the requested business.
- Queue Admin access requires both an active Queue Admin parent assignment for the business and an active child assignment to the exact queue. An assignment to another queue or business is insufficient.
- An active Business Admin assignment can authorize business-level management and queues within that business. A Queue Admin is limited to explicitly assigned queues.
- Platform `ADMIN` alone does not satisfy either ordinary assignment check.
- Customer history and leave operations use the authenticated subject and verify ownership; supplied entry/session IDs are looked up within the requested scope.

Revoked assignment rows remain as history and do not authorize subsequent protected requests. Re-granting creates a new assignment row rather than reactivating the old one. These resource-level checks limit the impact of a forged or overly broad client resource ID and allow assignment revocation to take effect without waiting for a JWT to expire.

## 5. Cookies and CSRF

### Refresh-token cookie

Auth returns the access JWT in its JSON response. Refresh tokens are opaque random values; Auth stores only their SHA-256 hashes in PostgreSQL and sends the raw value in a cookie. Refresh rotates the token, replaces the cookie, and returns a new access JWT. Reuse of a revoked refresh token triggers revocation of active tokens in that token family. Logout revokes the presented refresh token and clears the cookie; it does not invalidate an already-issued access JWT.

| Cookie setting | Development | Production |
|---|---|---|
| Name | `lineless_refresh` | `REFRESH_COOKIE_NAME`, default `lineless_refresh` |
| Path | `/api/auth` | `/api/auth` |
| `HttpOnly` | `true` | `true` |
| `Secure` | `false` | `true` |
| `SameSite` | `Lax` | `REFRESH_COOKIE_SAME_SITE`, default `Lax` |
| Max age | Configured refresh-token lifetime | Configured refresh-token lifetime |

The refresh cookie is not readable by browser JavaScript. The production `Secure` setting requires HTTPS in deployment.

### CSRF protection

Auth uses Spring Security CSRF protection with SPA support and `CookieCsrfTokenRepository.withHttpOnlyFalse()`. A browser first calls public `GET /api/auth/csrf`; Auth returns the token and sets the readable `XSRF-TOKEN` cookie. For state-changing requests, browser code sends the token in `X-XSRF-TOKEN` as well as returning the cookie. Auth CORS configuration allows credentials and explicitly allows that header for configured origins.

All Auth POST flows are configured `permitAll` for bearer authentication, but that does **not** disable CSRF checks. Browser requests to registration, login, Google login, refresh, logout, email verification/resend, and password-reset endpoints still need a valid CSRF token. Safe GET requests, including token retrieval, do not require a CSRF token. Queue Service is stateless bearer-token API security and disables CSRF; its authentication and authorization rules are separate from Auth's cookie-backed browser flows.

## 6. Password and account security

- **Passwords:** Auth hashes passwords with BCrypt; raw passwords are not stored.
- **Email verification:** Registration creates an unverified `USER` account and sends a one-time verification link. Verification tokens are stored hashed and expire after 15 minutes. Password login requires an active account with verified email.
- **Password reset:** Reset tokens are stored hashed, are one-time, and expire after 15 minutes. A successful reset changes the password hash and revokes active refresh sessions. Existing access JWTs expire normally.
- **Google authentication:** Auth validates Google's signed ID token using Google's JWK set, expected issuer, configured client ID as audience, and standard timestamp validation before creating or linking a verified user. The resulting LineLess access and refresh tokens follow the normal Auth flow.
- **Refresh and logout:** Refresh tokens are generated from cryptographically random bytes, stored only as hashes, rotated on use, and revocable. Logout revokes a refresh token when present and clears the browser cookie.

Auth responses avoid revealing whether an account exists in registration, resend-verification, and forgot-password flows. Never log or share raw password-reset, email-verification, access-token, or refresh-token values.

## 7. Rate limiting

Auth uses Bucket4j token buckets backed by Redis through a distributed Redis proxy manager. The state is shared by Auth instances connected to the same Redis. Email values are trimmed and lowercased before SHA-256 hashing; IP values are SHA-256 hashed. Keys also include an operation-specific prefix. Refill is greedy over the listed duration, not a calendar-aligned fixed window.

| Auth operation | Email bucket | IP bucket | Consumption behavior |
|---|---|---|---|
| `POST /api/auth/login` | 5 per 15 minutes | 20 per 15 minutes | Failed attempts consume tokens; successful password verification resets the email bucket, not the IP bucket. |
| `POST /api/auth/register` | 3 per hour | 5 per hour | Each request consumes from both before account creation/existence handling. |
| `POST /api/auth/forgot-password` | 3 per 15 minutes | 10 per hour | Each request consumes from both, including unknown or inactive accounts. |
| `POST /api/auth/resend-verification` | 3 per 15 minutes | 10 per hour | Each request consumes from both. |

Other flows, including Google login, refresh, logout, verify-email, and reset-password submission, do not currently use these rate limiters. A rejected bucket returns **429 Too Many Requests**. Redis/Bucket4j infrastructure errors fail closed for the affected limited request and return **503 Service Unavailable**; the current implementation does not fall back to a local in-memory bucket. Bucket operations use a two-second request timeout and CAS retries.

The Auth controller obtains the client address with `HttpServletRequest.getRemoteAddr()`. It does not parse `Forwarded` or `X-Forwarded-For`; a caller-supplied forwarding header is not used as the rate-limit identity. Behind a reverse proxy, the observed direct peer may be the proxy unless a trusted proxy integration is deliberately configured. Do not enable trust in arbitrary forwarded headers.

### Planned rate-limit responsibilities

These are architecture recommendations, not current controls:

- **Auth Service:** retain account- and IP-aware limits for authentication and account-recovery abuse.
- **API Gateway:** after routes and trusted ingress are implemented, consider general API traffic limits at the perimeter. Gateway rate limiting does not yet exist.
- **Queue Service:** add targeted business/queue operation protections only when abuse or load warrants them; Queue Service currently has no Redis dependency or general rate limiter.
- **Notification Service:** focus on Kafka consumer backpressure, retry, and dead-letter behavior rather than generic HTTP rate limits; it currently only logs Kafka records and has no delivery pipeline.

## 8. Trust boundaries and deployment

The intended production request path is external client -> trusted edge/proxy -> API Gateway -> Auth or Queue Service. Gateway routing and JWT validation are planned, not implemented. Auth and Queue must continue to validate bearer tokens independently. Do not treat `X-User-Id`, role headers, business IDs, queue IDs, or other client-provided identity/scope headers as trusted authentication. Derive identity from the validated token and authorization from service-owned state.

When a trusted edge is introduced, it must remove untrusted incoming forwarding and identity headers, establish the actual client address, and ensure services are reachable only through trusted network paths. Rate limiting should use the real client address only when the proxy chain is explicitly trusted and configured. Local Compose publishes Auth and Queue ports for development; deployment network policy should prevent unintended direct access to internal service ports.

Development properties contain local fallback values and paths for development only. Production profiles require environment-provided keys, issuer/audience, database, Redis, CORS, and mail settings as applicable. Use a secret manager or protected deployment secret mechanism for private keys and credentials; keep `.env`, local key material, and production secrets out of Git. Local Docker Compose and the production overlay are not complete production hardening by themselves.

## 9. Known security limitations

### Verified current limitations

- The API Gateway has no configured routes or JWT validation, so it does not currently enforce an external security perimeter.
- Local Compose exposes Auth and Queue directly; there is no functioning Gateway path to require.
- Auth issues only `USER` and `ADMIN`; `BUSINESS_ADMIN` and `QUEUE_ADMIN` are not implemented as Auth roles. Queue Service currently derives scoped administrator access from assignments.
- Access JWTs are not immediately revoked by logout or password reset; they remain usable until expiry. Refresh sessions are revoked separately.
- Auth rate limiting uses the direct servlet remote address and is not configured to trust a reverse proxy's real-client-IP header.
- The Notification Service logs the full raw Kafka record value without redaction. It does not yet receive Queue Service's `queue-events` topic or send notifications.
- Local development and Compose contain development defaults; production secrets, broker security, trusted ingress, and network restrictions require deployment-specific configuration.

### Planned improvements

Implement Gateway routes and token validation without weakening Auth/Queue validation; add administrator role claims to Auth while preserving Queue assignment checks; establish trusted proxy/network boundaries; and align Notification event handling with idempotency and safe logging. None of these planned changes should be described as current protections until verified in code.
