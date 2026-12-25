# Security

This document explains what `appsec-java-core` protects, from whom, and how each protection can be checked.

## Reporting a vulnerability

Please do not publish details of a vulnerability in a public issue. Open an issue that only says you want to report a security problem, and a private channel will be arranged from there.

A useful report includes the affected endpoint or file, the steps to reproduce the problem, and what an attacker gains from it. This is a personal project, so there is no guaranteed response time.

## Scope

The API registers and authenticates users, applies USER and ADMIN roles, and records security events. It is a portfolio project and has no real customers.

- **Covered:** the Java API, its use of PostgreSQL and Redis, and the image scan before publishing.
- **Not covered:** the frontend in depth, the rest of the CI pipeline, the Kubernetes manifests, and the Google and GitHub login services.

## Assets

| Asset | Where it lives | Worst case |
|---|---|---|
| JWT private key | `APP_JWT_PRIVATE_KEY` environment variable | An attacker impersonates an administrator and controls every account |
| Audit log | `audit_event` table | Someone deletes their own entries, and nobody can tell who did it or what they did |
| User data | `users` table | All user information is stolen, and any recovered passwords are tried on other sites |
| Refresh tokens | User's browser (`localStorage`). The `refresh_tokens` table stores only a hash | Whoever copies one can keep renewing it and stay in the account without the password |

## Trust boundaries

A trust boundary is a point where data arrives from somewhere the API does not control, so it must be checked.

| Boundary | Rule |
|---|---|
| Browser to API | The browser belongs to the user, who can change anything in it or skip it completely. The API checks identity, role and input on every request, whatever the page already checked. |
| Proxy to API | Any client can send an `X-Forwarded-For` header and claim another IP. The API ignores it unless the connection comes from an address in `app.trusted-proxies`. |
| API to PostgreSQL and Redis | The API trusts what they return, so they must not be reachable by users. `docker-compose.yml` publishes their ports and uses simple passwords, which makes it suitable for local development only. |

## Threats and controls

| Threat | Control | Evidence |
|---|---|---|
| A user calls admin endpoints directly | `/api/v1/admin/**` requires the ADMIN role on the server | `AdminControllerTest`, `scripts/verify/checks.py` |
| Someone forges or edits a JWT | Every token's RSA signature and expiry are verified | `JwtServiceTest`, `scripts/verify/checks.py` |
| Password guessing | 5 login requests per minute per IP, and a 15-minute lock after 10 failures on one account | `LoginAttemptServiceTest`, `scripts/verify/checks.py` |
| Logging in with a password leaked elsewhere | New passwords found in public breaches are rejected | `BreachedPasswordServiceTest` |
| Logging in with a stolen password | Optional second factor. Codes work once, and there are 5 attempts per user every 15 minutes | `TwoFactorIntegrationTest`, `scripts/verify/checks.py` |
| Bypassing the rate limit with a fake IP | `X-Forwarded-For` is accepted only from trusted proxies | `RateLimitFilterIntegrationTest` |
| A stolen refresh token keeps working | Logout and password change revoke every refresh token of the user | `SessionRevocationIntegrationTest`, `scripts/verify/checks.py` |
| A session on a lost or unknown device | Users see their sessions and close them one by one | `SessionIntegrationTest`, `scripts/verify/checks.py` |
| Tokens leak through browser history or logs | The OAuth2 redirect carries a one-time code that expires in 60 seconds | `OAuth2LoginCodeIntegrationTest`, `OAuth2LoginSuccessHandlerTest` |
| A user reads the activity or IP address of others | Audit events require the ADMIN role | `AuditEventControllerTest`, `scripts/verify/checks.py` |
| A vulnerable image is published | The image is scanned first, and a fixable CRITICAL vulnerability stops the job | `.github/workflows/docker.yml` |
| Password cracking after a database leak | Passwords are stored as BCrypt hashes, which are slow to test | `SecurityConfig`, `AuthService` |
| TOTP secret theft from the database | Secrets are encrypted with a key that is not in the database. Recovery codes are stored as SHA-256 hashes | `TotpSecretCipherTest`, `TwoFactorIntegrationTest` |
| Refresh token theft from the database | Only a SHA-256 hash of each random token is stored | `RefreshTokenServiceTest` |
| A user denies having done something | Requests and security events are recorded with the user and the time | `AuditLoggingIntegrationTest` |

## Design decisions

### Two tokens instead of one

The access token lasts 15 minutes and the refresh token 7 days. A stolen access token is useful only for a short time, and the user does not have to type the password every 15 minutes. The cost is that the refresh token becomes the more valuable one to steal.

### The role is read from the database

The JWT contains a role, but the API does not use it to authorize requests. It loads the user from the database each time. An administrator who loses the role therefore loses access on the next request, without waiting for the token to expire. The cost is one extra database query per authenticated request.

### Protections that use Redis stay open if it fails

Rate limiting, account lockout and the list of logged-out access tokens use Redis. If Redis is down, users can still log in and work, but those protections stop. OAuth2 login and the second login factor are the exceptions: they stop working, because their one-time data is stored there. Skipping the second factor when Redis fails would let a stolen password in. This favours availability over protection. For a bank, the opposite choice could be the right one.

## Known limitations

- **Tokens are stored in `localStorage`.** Malicious JavaScript running on the page could read them.
- **The audit log is not tamper-proof.** Anyone with write access to the database can change it. Real customers would need a copy in a separate system.
- **The second login factor is optional.** For users who do not enable it, a stolen password is enough to log in. OAuth2 accounts depend on the second factor of their provider.
- **Losing the phone and the recovery codes locks the account.** There is no self-service recovery, and administrators have no endpoint to reset the second factor.
- **A closed session can last up to 15 minutes more.** Closing it stops its refresh token, but the access token already issued works until it expires. The device name comes from the browser and can be forged.
- **Phishing can still work.** A fake page can ask for a code and use it within its 30 seconds. Passkeys would prevent this.
- **The API does not provide HTTPS itself.** It needs a proxy or load balancer in front of it.
- **The breached password check can be skipped.** If Have I Been Pwned does not answer in 2 seconds, the password is accepted so that users can still register. Passwords set before the check existed are not reviewed.
- **Access tokens outlive a password change.** An access token issued before the change works until it expires, at most 15 minutes later.
- **OAuth2 codes are not tied to the browser that started the login.** An attacker could send someone a link with the attacker's own code and log them into the attacker's account.
- **Three CRITICAL advisories are accepted for now.** They affect Spring features this API does not use, and the fix requires Spring Boot 4. They are listed with an expiry date in `.trivyignore.yaml`.
