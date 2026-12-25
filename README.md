# appsec-java-core

A Spring Boot REST API built to practise application security: authentication, roles, rate limiting, audit logging and a CI pipeline that blocks vulnerable images. The main protections are covered by tests and by the end-to-end checks in `scripts/verify/`.

See [docs/SECURITY.md](docs/SECURITY.md) for the threat model and known limitations.

## Quick start

### With Docker Compose (recommended)

```bash
# First time only, and only if you have no .env yet: development keys and metrics password
bash scripts/generate-jwt-keys.sh > .env

# Starts the API with PostgreSQL, Redis, Prometheus, Grafana and Loki
docker compose up --build
```

The app is ready when `/actuator/health` returns `{"status":"UP"}`.

### Local dev (API outside Docker)

```bash
docker compose up postgres redis -d
set -a; source .env; set +a      # the app needs the JWT keys
./mvnw spring-boot:run
```

Register a user, then use the token on protected endpoints:

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"choose-a-long-passphrase"}' | jq -r .token)

curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/users/me
```

Interactive API docs: **http://localhost:8080/swagger-ui.html**

---

## Architecture

```
Request
  │
  ├─ RequestIdFilter         — assigns/echoes X-Request-Id, sets MDC
  ├─ JwtAuthenticationFilter — validates RS256 Bearer token, sets SecurityContext
  ├─ [Spring Security]       — CORS, CSRF disabled, header writers, authz, oauth2Login
  ├─ AuditLoggingFilter      — records every request to audit_event table + metrics
  ├─ RateLimitFilter         — fixed-window per (path × client IP)
  └─ DispatcherServlet       — controller routing, @Valid, GlobalExceptionHandler
```

### OAuth2 login flow

```
Browser → /oauth2/authorization/google  (or /github)
        ← redirect to provider
Provider → /login/oauth2/code/google
        → OAuth2LoginSuccessHandler
              findOrCreateOAuth2User(provider, sub, email)
              issue one-time code (60 s, stored in Redis)
        ← redirect to {app.oauth2.redirect-uri}?code=<one-time code>
Frontend → POST /api/v1/auth/oauth2/exchange
        ← access token + refresh token
```

---

## Threat model

| Threat | STRIDE | Control | Where |
|--------|--------|---------|-------|
| Unauthenticated access to protected data | Spoofing | JWT RS256 + `authenticated()` authorization | `SecurityConfig`, `JwtAuthenticationFilter` |
| Privilege escalation (USER acting as ADMIN) | Elevation | `hasRole("ADMIN")` checked on every request against the role stored in the database | `SecurityConfig`, `AdminController` |
| Brute-force login | Spoofing | 5 req/min per IP on login and on register; account locked for 15 min after 10 failures | `RateLimitFilter`, `LoginAttemptService` |
| Reused, already leaked passwords | Spoofing | Registration and password change reject passwords found in public breaches | `BreachedPasswordService` |
| Stolen password | Spoofing | Optional second factor (TOTP) with single-use codes, 5 attempts per user every 15 min and recovery codes | `TwoFactorService`, `Totp` |
| Leaked TOTP secrets | Information Disclosure | Encrypted with AES-256-GCM, with a key kept outside the database | `TotpSecretCipher` |
| Stolen refresh token | Spoofing | Logout and password change revoke every refresh token of the user | `RefreshTokenService` |
| Unnoticed session on another device | Spoofing | Users can list and close their own sessions | `SessionController`, `RefreshTokenService` |
| Tokens leaked through URLs | Information Disclosure | The OAuth2 redirect carries a one-time code, never a token | `OAuth2LoginCodeService` |
| Users reading the activity of others | Information Disclosure | Audit events and metrics are not available to the USER role | `SecurityConfig` |
| API abuse / DoS via legitimate endpoints | Denial of Service | Rate limiter: 30 req/min on `/ping`, 120 req/min on the audit endpoint | `RateLimitFilter` |
| IP spoofing via X-Forwarded-For | Spoofing | XFF only trusted from known proxy IPs (`app.trusted-proxies`) | `TrustedProxyConfig` |
| Weak password storage | Information Disclosure | BCrypt with work factor 10 (`BCryptPasswordEncoder`) | `AuthService`, `SecurityConfig` |
| JWT algorithm confusion (HS256 downgrade) | Tampering | RS256 enforced by fixed `JwtService` parser; no algorithm header trust | `JwtService` |
| Clickjacking | Tampering | `X-Frame-Options: DENY` | `SecurityConfig` headers |
| MIME sniffing | Tampering | `X-Content-Type-Options: nosniff` | `SecurityConfig` headers |
| Protocol downgrade (HTTP) | Tampering | `Strict-Transport-Security: max-age=31536000; includeSubDomains` | `SecurityConfig` headers |
| Inline script injection | Injection | `Content-Security-Policy: default-src 'self'` | `SecurityConfig` headers |
| Cross-Origin data theft | Information Disclosure | CORS allowlist (`app.cors.allowed-origins`), credentials allowed only for listed origins | `SecurityConfig` CORS |
| Mass assignment / malformed input | Tampering | `@Valid` on all request bodies; `GlobalExceptionHandler` → 400 problem+json | DTOs, `GlobalExceptionHandler` |
| Untracked security incidents | Repudiation | Every HTTP request recorded in `audit_event` with actor, IP, requestId, duration | `AuditLoggingFilter`, `AuditEventService` |
| Trace correlation loss across services | Repudiation | `X-Request-Id` propagated in MDC and in every audit record | `RequestIdFilter` |
| Container running as root | Elevation of Privilege | Non-root `appuser` in Dockerfile | `Dockerfile` |
| Known CVEs in container image | Tampering | Images with a fixable CRITICAL CVE are not published; exceptions are listed with an expiry date | `docker.yml`, `.trivyignore.yaml` |
| Rate limiter state lost on restart | Denial of Service | Redis-backed rate limiter available (`app.ratelimit.type=redis`) for multi-instance deployments | `RedisRateLimiter` |

---

## Security review

The API was reviewed against its own documentation. Findings 1, 2, 4 and 5 were reproduced on a running stack; 3 and 6 were confirmed in the code. Every fix except 3, which is a workflow change, started with a failing test.

| # | Problem found | Fix |
|---|---------------|-----|
| 1 | Any user could read the activity and IP address of everyone else | Audit events require the ADMIN role |
| 2 | Refresh tokens kept working for up to 7 days after logout or a password change | Both actions revoke them |
| 3 | Images were published before being scanned, and the scan never failed. The last one had 11 fixable CRITICAL CVEs | Scan first, publish only if the gate passes, action pinned by commit |
| 4 | A Redis outage made requests wait 60 s and return 401, although the design is fail-open | Errors are handled and timeouts are 500 ms |
| 5 | Prometheus could not read metrics, but any regular user could | Dedicated scrape account; other metrics require ADMIN |
| 6 | The JWT travelled in the OAuth2 redirect URL | One-time code valid for 60 s |

---

## Design decisions

### JWT: RS256 over HS256
RS256 (asymmetric RSA-2048) was chosen over HS256 (symmetric HMAC). In a microservices topology, downstream services can verify tokens using the public key without ever seeing the signing secret. With HS256, any verifier is also a potential signer.

**Tradeoff**: RS256 tokens are ~400 bytes larger and signing is ~5× slower. For a high-traffic API, consider EC keys (ES256) for smaller size and equivalent security.

### Rate limiting: in-memory (default) or Redis (distributed)
The `InMemoryRateLimiter` uses a fixed-window counter in a `ConcurrentHashMap`. Zero-dependency and sufficient for a single-instance deployment. The `RateLimiter` interface is the Strategy abstraction — swap to `RedisRateLimiter` with one config property.

`RedisRateLimiter` executes an atomic Lua script (`INCR` + `EXPIRE` in one round-trip), making it safe under horizontal scale-out with no TOCTOU gap. **Fail-open**: if Redis is unreachable, requests are allowed through rather than blocking the service. Redis timeouts are 500 ms so that an outage does not stall requests; `RedisOutageIntegrationTest` covers this.

Enable Redis rate limiting: `app.ratelimit.type=redis` (requires `REDIS_HOST`/`REDIS_PORT`).

### OAuth2 hybrid: provider flow → internal JWT
OAuth2/OIDC login uses Spring Security's standard flow (including session for state exchange), but the `OAuth2LoginSuccessHandler` redirects the frontend with a one-time code that it exchanges for an internal RS256 JWT and a refresh token. The code is used because URLs end up in browser history and logs. API calls then authenticate with the JWT. Password-based and OAuth2 accounts coexist in the same `users` table.

### Audit log: relational DB, not a log file
Audit events are written to PostgreSQL via JPA. Queryable, retainable for compliance, and accessible to a DBA without shell access. Each write adds ~1 ms and executes in the `finally` block after the response is committed.

### Error responses: RFC 9457 Problem Detail
All errors use `Content-Type: application/problem+json` with `status`, `title`, `detail`, `path`. `GlobalExceptionHandler` is the single mapping point from exceptions to HTTP status codes.

### Container: non-root, distroless-style JRE
Multi-stage Dockerfile: Maven + JDK 21 builds the fat JAR, then copies it into a `eclipse-temurin:21-jre-alpine` image. A dedicated `appuser` (no shell, no sudo) runs the process. JVM is container-aware (`-XX:+UseContainerSupport`, `-XX:MaxRAMPercentage=75`).

---

## API reference

### Auth (public)

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/v1/auth/register` | Create account: returns access and refresh tokens |
| POST | `/api/v1/auth/login` | Authenticate: returns access and refresh tokens |
| POST | `/api/v1/auth/refresh` | Exchange a refresh token for a new pair |
| POST | `/api/v1/auth/oauth2/exchange` | Exchange the one-time OAuth2 code for tokens |
| POST | `/api/v1/auth/2fa/verify` | Second login step: exchange `twoFactorToken` and a code for tokens |
| POST | `/api/v1/auth/logout` | Blacklist the access token and revoke all refresh tokens |

### User profile (JWT required)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/v1/users/me` | Return own profile (id, username, role, email, provider) |
| PATCH | `/api/v1/users/me/password` | Change password (local accounts only) |
| POST | `/api/v1/users/me/2fa/setup` | Create a TOTP secret (needs the password) |
| POST | `/api/v1/users/me/2fa/confirm` | Enable two-factor login and get the recovery codes |
| POST | `/api/v1/users/me/2fa/disable` | Disable it (needs the password and a code) |
| GET | `/api/v1/users/me/sessions` | List own active sessions with device, IP and last use |
| DELETE | `/api/v1/users/me/sessions/{id}` | Close one of the own sessions |

### OAuth2 (JWT required)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/v1/oauth2/userinfo` | OIDC-like identity: sub, email, provider, oauth2User flag |

### OAuth2 login (browser redirect — no JWT)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/oauth2/authorization/google` | Start Google OIDC flow |
| GET | `/oauth2/authorization/github` | Start GitHub OAuth2 flow |

### Admin (JWT + ADMIN role)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/v1/admin` | Admin status |
| GET | `/api/v1/admin/users` | List users |
| PATCH | `/api/v1/admin/users/{id}/role` | Change a role |
| PATCH | `/api/v1/admin/users/{id}/status` | Enable or disable an account |
| DELETE | `/api/v1/admin/users/{id}` | Delete a user |

### Audit (JWT + ADMIN role)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/v1/audit-events/recent` | Audit events, newest first, paginated |

### Observability

| Method | Path | Access | Description |
|--------|------|--------|-------------|
| GET | `/actuator/health` | Public | Overall health (UP / DOWN) |
| GET | `/actuator/health/liveness` | Public | Kubernetes liveness probe |
| GET | `/actuator/health/readiness` | Public | Kubernetes readiness probe |
| GET | `/actuator/metrics` | ADMIN | Micrometer counters |
| GET | `/actuator/prometheus` | `prometheus` account (HTTP Basic) | Scrape endpoint |

Custom metrics: `http.requests.total`, `ratelimit.blocked.total`, `auth.failures.total`.

### Documentation (public)

| Method | Path | Description |
|--------|------|-------------|
| GET | `/v3/api-docs` | OpenAPI 3.0 JSON spec |
| GET | `/swagger-ui.html` | Swagger UI (redirects to `/swagger-ui/index.html`) |

---

## CI/CD

Two GitHub Actions workflows:

| Workflow | Trigger | Steps |
|----------|---------|-------|
| **CI — Test & Coverage** (`ci.yml`) | PRs and pushes to `main` | Java 21 setup → `./mvnw test` (`RUN_TC=true`) → JaCoCo report → frontend lint, tests and build. A second job starts the full stack and runs `scripts/verify/checks.py` |
| **Docker — Build & Scan** (`docker.yml`) | Push to `main` only | Build image locally → Trivy report to the GitHub Security tab → **Trivy gate: a fixable CRITICAL stops the job** → push the scanned image |

Both workflows cache Maven dependencies and Docker layers via GitHub Actions cache.

---

## Security response catalogue

All errors follow RFC 9457 (`application/problem+json`):

| Scenario | Status | title |
|----------|--------|-------|
| No / invalid JWT | 401 | Unauthorized |
| Valid JWT, wrong role | 403 | Forbidden |
| Input validation failure | 400 | Validation Failed |
| Username already taken | 409 | Conflict |
| Rate limit exceeded | 429 | Too Many Requests |
| Route not found | 404 | Not Found |
| Internal error (details hidden) | 500 | Internal Server Error |

---

## Running tests

```bash
./mvnw test                    # container-based tests are skipped if Docker is not running
RUN_TC=true ./mvnw test        # full suite, as in CI (needs Docker)
bash scripts/verify/run.sh all # full suite plus end-to-end checks in an isolated stack

# Coverage report (≥70% line required by JaCoCo gate):
start target/site/jacoco/index.html   # Windows
open target/site/jacoco/index.html    # macOS/Linux
```

---

## Configuration

| Property / Env Var | Default | Description |
|--------------------|---------|-------------|
| `APP_JWT_PRIVATE_KEY` | none, required | PKCS8 RSA-2048 private key (Base64 DER) |
| `APP_JWT_PUBLIC_KEY` | none, required | X509 RSA-2048 public key (Base64 DER) |
| `METRICS_PASSWORD` | empty | Password of the `prometheus` account. Empty keeps `/actuator/prometheus` closed |
| `TOTP_ENCRYPTION_KEY` | empty | 32 random bytes in Base64 that encrypt the TOTP secrets. Empty = two-factor authentication cannot be set up. If it changes, users who enabled it can no longer log in |
| `BREACH_CHECK_ENABLED` | `true` | Check new passwords against Have I Been Pwned. Only the first 5 characters of the SHA-1 hash are sent |
| `app.jwt.expiration-ms` | `900000` | Access token lifetime in ms (15 min) |
| `app.cors.allowed-origins` | `http://localhost:3000`, `5173`-`5175` | Comma-separated allowed CORS origins |
| `app.trusted-proxies` | `127.0.0.1,::1` | IPs allowed to set `X-Forwarded-For` |
| `app.ratelimit.type` | `memory` | Rate limiter backend: `memory` or `redis` |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis connection. Also used for the JWT blacklist, account lockout and OAuth2 codes |
| `OAUTH2_REDIRECT_URI` | `http://localhost:5173/oauth2/redirect` | Frontend URI receiving `?code=<one-time code>` after OAuth2 login |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | placeholder | Google OAuth2 credentials |
| `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` | placeholder | GitHub OAuth2 credentials |
| `spring.profiles.active` | `default` | Set to `prod` for structured JSON logging |

---

## Stack

- **Java 21**, Spring Boot 3.5, Spring Security 6
- **Spring Security OAuth2 Client** — Google OIDC + GitHub OAuth2
- **PostgreSQL 16** + Flyway (schema migrations, V1-V8)
- **Redis 7** — distributed rate limiting, JWT blacklist, account lockout, OAuth2 codes
- **jjwt 0.12** — JWT RS256 signing/validation
- **springdoc-openapi 2.8** — OpenAPI 3.0 spec + Swagger UI
- **Micrometer** + Spring Actuator — metrics + Kubernetes health probes
- **Logstash Logback Encoder** — structured JSON logs (`prod` profile)
- **Testcontainers** — PostgreSQL + Redis integration tests
- **JaCoCo** — line coverage gate ≥70%
- **Docker** multi-stage image (JDK build → JRE 21 Alpine runtime, non-root user)
- **Trivy** — container scanning in CI (fixable CRITICAL = image not published)
