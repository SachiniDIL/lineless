# API Gateway

The API Gateway is intended to be LineLess's HTTP entry point. It is currently a Spring Cloud Gateway MVC scaffold. It has no configured routes, JWT validation, or Gateway-specific security policy, so it does not currently proxy requests to Auth or Queue Service.

Related documents: [root README](../../README.md), [architecture design](../../DESIGN.md), [security and identity](../../docs/security-and-identity.md), [development guide](../../docs/development.md), and [deployment guide](../../docs/deployment.md).

## 1. Service overview

A Gateway normally accepts external HTTP requests, applies perimeter controls, and forwards them to the service that owns each API. In LineLess, the intended Gateway routes are Auth and Queue Service APIs. Notification Service currently communicates through Kafka and has no HTTP controller, so it does not need an ordinary HTTP Gateway route.

The repository currently has only the Gateway application bootstrap class and a Spring application property. The Compose file maps host port 8080 and supplies proposed service URLs, but there is no application route configuration consuming them. Auth and Queue are separately published on local ports 8083 and 8081.

## 2. Current implementation

### Dependencies

The POM uses Java 21, Spring Boot 4.1.2, and Spring Cloud 2025.1.4. Its application dependencies include:

| Dependency | Present capability on the classpath | Configured behavior in this service |
|---|---|---|
| spring-cloud-starter-gateway-server-webmvc | Spring Cloud Gateway MVC support | No Gateway routes are declared. |
| spring-boot-starter-security | Spring Security | No Gateway-specific SecurityFilterChain is declared. |
| spring-boot-starter-security-oauth2-resource-server | OAuth2 bearer-token resource-server support | No JwtDecoder or resource-server policy is configured. |
| spring-boot-starter-actuator | Actuator support | No Gateway-specific Actuator exposure or health configuration is present. |
| Lombok | Compile-time helper, optional | No Gateway behavior depends on it currently. |

The test dependencies support Actuator and Spring Security testing, but the existing test does not exercise them.

### What currently works

- ApiGatewayApplication starts a Spring Boot application.
- The application property sets spring.application.name to api-gateway.
- Spring Boot uses port 8080 by default because no Gateway server port is configured.
- The only test is ApiGatewayApplicationTests.contextLoads, which checks that the Spring context starts.

There are no configured routes, route predicates, path rewrites, service target properties, explicit timeout/retry settings, custom security filter chain, JWT decoder, key loader, CSRF configuration, Gateway rate limiter, or Gateway-specific controller. The security and OAuth dependencies alone do not implement those behaviors. Spring Security may apply its framework defaults, but those defaults are not an intentional LineLess Gateway policy and are not covered by the current test.

For comparison, Auth Service has an explicit stateless JWT resource-server filter chain, browser-oriented CSRF handling, and explicit public Auth/health paths. Queue Service has its own explicit JWT resource-server rules, public discovery routes, USER-only customer-history access, and service-layer assignment checks for administrative resources. The Gateway currently has none of those explicit policies; adding Gateway checks must not replace either service's validation or authorization.

No Dockerfile or Gateway CI workflow exists. The root Compose file references a missing backend/api-gateway/Dockerfile and defines an 8080 mapping, but that service cannot currently be built from the repository. The checked-in Auth and Queue CI workflows do not run Gateway tests.

## 3. Planned routing architecture

The following routes are proposed, not implemented. Preserve the original request path so the target service receives the controller path it already serves.

| Incoming path | Intended target | Path behavior |
|---|---|---|
| /api/auth/** | Auth Service at http://auth-service:8083 on the Compose network; localhost:8083 from a host-run Gateway | Preserve /api/auth/... unchanged. |
| /api/v1/** | Queue Service at http://queue-service:8081 on the Compose network; localhost:8081 from a host-run Gateway | Preserve /api/v1/... unchanged. |

Example planned flow:

```
flowchart LR
    Browser[Browser or API client]
    Gateway[Planned Gateway :8080]
    Auth[Auth Service :8083]
    Queue[Queue Service :8081]
    Browser -->|/api/auth/...| Gateway
    Browser -->|/api/v1/...| Gateway
    Gateway -->|Preserve path| Auth
    Gateway -->|Preserve path| Queue
```

The Compose environment already contains AUTH_SERVICE_URL=http://auth-service:8083 and QUEUE_SERVICE_URL=http://queue-service:8081, but the current Gateway does not read them. Those are usable local target addresses for future route configuration, not active routes. A host-run Gateway would need host-reachable addresses instead.

Keep Notification Service out of these HTTP routes unless it later gains an HTTP API. Its current responsibility is consuming Kafka records.

Use explicit route matching and avoid a broad catch-all route that can shadow one service with another. Do not rewrite or strip the API prefixes unless the target controller mappings are changed and tested together.

## 4. Planned JWT and security design

### Current contract to validate

Auth Service signs access tokens using its RSA private key. Queue Service independently validates tokens using the public key and explicitly configures RS256, issuer, timestamp, audience, and subject validation. The current Auth token carries a UUID subject, issuer, audience, issued-at and expiration timestamps, token ID, and a roles claim. Current Auth roles are USER and ADMIN.

The Gateway has no JWT validation today. If Gateway validation is added:

- Configure it as a resource server using the trusted RSA public key only. Never mount or configure Auth's private signing key in Gateway.
- Require RS256 and validate signature, issuer, audience, and standard timestamp claims, including expiration.
- Use the issuer and audience values aligned with Auth and Queue configuration. Current defaults are https://lineless-auth and lineless-api; deployed values come from environment configuration.
- Keep public Auth flows and public Queue discovery accessible without a JWT, while requiring a valid token on protected routes. Route-level public access must match the downstream service's actual security rules.
- Forward the original bearer token where needed. Auth and Queue must continue validating tokens independently; Gateway validation does not replace service validation.
- Default unclassified routes to denial/authentication rather than accidentally making them public.

Do not trust caller-supplied identity, role, or authorization headers such as X-User-Id, X-Roles, or X-Authorities. The Gateway should remove such untrusted headers. Downstream services should derive identity from their own validated token and apply their own resource-level checks. Queue Service must continue enforcing active business and queue assignments; a JWT role alone does not authorize arbitrary resources.

## 5. Cookies and CSRF

These are compatibility requirements for future routing; they are not Gateway features today.

Auth stores refresh tokens in an HttpOnly cookie scoped to /api/auth. Production configures the Secure attribute; development does not. Auth also uses Spring Security SPA CSRF support with a CSRF cookie that is readable by browser JavaScript. A browser flow obtains a CSRF token from Auth's GET /api/auth/csrf endpoint and sends it on protected state-changing requests according to Auth's security configuration.

A future Gateway must preserve Set-Cookie and Cookie headers and keep the /api/auth path intact so the refresh cookie reaches the intended requests. It must not disable or bypass Auth's CSRF checks. Configure any Gateway-level CSRF behavior deliberately for the browser/API model; do not assume bearer-token validation alone makes cookie-authenticated flows safe.

## 6. Rate limiting

Gateway rate limiting is not implemented and there is no Redis dependency or rate-limit configuration in the Gateway POM.

The proposed responsibilities differ:

- Gateway may apply broad perimeter limits for traffic floods and expensive API classes, using a trustworthy client address and/or authenticated principal after token validation.
- Auth already applies selected authentication-specific account/email and IP-based limits backed by Redis and Bucket4j. Those limits protect login/account-recovery flows and should remain in Auth.
- Both layers may limit a request for different reasons: a perimeter limit controls overall traffic; an Auth limit controls abuse of a particular identity or authentication flow. Coordinate thresholds so ordinary users are not unintentionally double-throttled.
- Do not trust arbitrary X-Forwarded-For values. A trusted ingress must strip client-supplied forwarding headers and set the real client address before Gateway uses it.

Choose limits based on measured traffic and abuse cases. No Gateway limit values, Redis integration, or distributed counter behavior are configured today.

## 7. Configuration

### Existing configuration

| Source | Current value or setting | Status |
|---|---|---|
| backend/api-gateway/src/main/resources/application.properties | spring.application.name=api-gateway | The only Gateway application property. |
| Spring Boot default | HTTP port 8080 | No server.port property overrides it. |
| Root Compose environment | AUTH_SERVICE_URL=http://auth-service:8083 | Defined but not consumed by Gateway code. |
| Root Compose environment | QUEUE_SERVICE_URL=http://queue-service:8081 | Defined but not consumed by Gateway code. |
| Root Compose environment | JWT_PUBLIC_KEY_PATH=/run/secrets/jwt-public.pem | Defined and the public key is mounted, but no Gateway code loads it. |

### Future configuration decisions

The following are design work, not existing properties: Auth and Queue route targets, connect/response timeouts, retry policy, JWT public-key location, issuer and audience, public-route policy, trusted proxy behavior, and Gateway rate limits.

Use externalized properties/environment variables for deployment-specific targets and trusted key/configuration locations. Keep secrets out of source control. Avoid automatic retries for state-changing requests unless idempotency is explicitly designed; no timeout or retry values are currently configured for Gateway forwarding.

## 8. Running and testing

From PowerShell, run the scaffold from its project directory:

    Set-Location backend/api-gateway
    .\mvnw.cmd spring-boot:run

The application uses the default port 8080. Its checked-in Maven Wrapper uses Maven 3.10.0 (wrapper version 3.3.4). Starting it does not provide a proxy because no routes are configured.

Run its current verification from the same directory:

    .\mvnw.cmd --batch-mode --no-transfer-progress clean verify

The only test is a Spring Boot context-load smoke test. It does not test route forwarding, public endpoints, JWT signature/issuer/audience/expiry validation, cookies, CSRF, timeouts, or downstream authorization. A Docker runtime is not required by the current Gateway test. See the shared [development guide](../../docs/development.md) for local infrastructure and service commands.

There is no Gateway Dockerfile and no Gateway GitHub Actions workflow. Root Compose currently cannot build this service as a container.

## 9. Implementation roadmap

1. **Routing:** Add explicit Auth and Queue MVC Gateway routes, preserve API prefixes, and add bounded connect/response timeouts.
2. **JWT validation:** Configure a public-key-only RS256 decoder with issuer, audience, expiry, and subject validation. Keep service-side validation intact.
3. **Security policy:** Define public Auth and discovery paths, protect other routes by default, and strip untrusted identity/role headers.
4. **Browser compatibility:** Test refresh-cookie forwarding and Auth CSRF behavior end to end.
5. **Network and proxy trust:** Configure trusted ingress headers, prevent direct external access to internal service ports, and avoid spoofable client-IP extraction.
6. **Rate limiting:** Add Gateway limits only after identity and proxy trust are defined; keep Auth's existing authentication limits.
7. **Integration tests and operations:** Test actual route forwarding and security behavior, then add container/CI support and suitable health/readiness checks.

## 10. Current limitations

Verified gaps in the current repository:

- No Gateway routes or path rewrite rules exist.
- No Gateway JWT decoder, issuer/audience/key configuration, or explicit security policy exists.
- The existing test only checks context startup.
- Compose target URL and public-key environment variables are not consumed by Gateway code.
- No Gateway Dockerfile, Docker health check, or CI workflow exists.
- Compose publishes Auth and Queue directly on their own ports; Gateway is not currently a required security perimeter.
- No Gateway rate limiting, trusted-proxy configuration, explicit downstream timeouts, or retry policy exists.
- Notification has no HTTP controller and remains a Kafka consumer, so no normal HTTP route is currently required.

