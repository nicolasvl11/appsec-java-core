package com.nicolas.appsec.auth;

import com.nicolas.appsec.audit.AuditEventService;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Supplier;

/**
 * Two-factor authentication with an authenticator app, for accounts that log in with a password.
 * OAuth2 accounts rely on the second factor of their provider.
 *
 * <p>Unlike the rate limiter, this service fails closed: without Redis there is no second step, and
 * therefore no login for accounts that use it.
 */
@Service
public class TwoFactorService {

    static final int MAX_ATTEMPTS = 5;
    static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(15);
    static final Duration LOGIN_TTL = Duration.ofMinutes(5);
    static final int RECOVERY_CODES = 8;

    private static final String ISSUER = "appsec-java-core";
    private static final String PATH = "/api/v1/users/me/2fa";
    private static final String LOGIN_PREFIX = "2fa:login:";
    private static final String ATTEMPTS_PREFIX = "2fa:attempts:";

    private final UserRepository users;
    private final RecoveryCodeRepository recoveryCodes;
    private final TotpSecretCipher cipher;
    private final StringRedisTemplate redis;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptService loginAttempts;
    private final RefreshTokenService refreshTokens;
    private final AuditEventService audit;
    private final Clock clock = Clock.systemUTC();
    private final SecureRandom random = new SecureRandom();

    public TwoFactorService(UserRepository users, RecoveryCodeRepository recoveryCodes, TotpSecretCipher cipher,
                            StringRedisTemplate redis, PasswordEncoder passwordEncoder,
                            LoginAttemptService loginAttempts, RefreshTokenService refreshTokens,
                            AuditEventService audit) {
        this.users = users;
        this.recoveryCodes = recoveryCodes;
        this.cipher = cipher;
        this.redis = redis;
        this.passwordEncoder = passwordEncoder;
        this.loginAttempts = loginAttempts;
        this.refreshTokens = refreshTokens;
        this.audit = audit;
    }

    // ── Setup ────────────────────────────────────────────────────────────────

    /** Creates a new secret. It has no effect until {@link #confirm} proves that the app has it. */
    @Transactional
    public TwoFactorSetupResponse setup(String username, String password) {
        User user = find(username);
        if (user.isOAuth2User()) {
            throw badRequest("Two-factor authentication is managed by " + user.getProvider() + " for this account.");
        }
        requireDisabled(user);
        requirePassword(user, password);

        byte[] secret = randomBytes(20);
        user.startTotpSetup(cipher.encrypt(secret, username));
        String encoded = Totp.base32(secret);
        return new TwoFactorSetupResponse(encoded,
                "otpauth://totp/" + ISSUER + ":" + username + "?secret=" + encoded + "&issuer=" + ISSUER);
    }

    /** Turns two-factor authentication on, ends the other sessions and returns the recovery codes. */
    @Transactional
    public RecoveryCodesResponse confirm(String username, String code) {
        User user = find(username);
        requireDisabled(user);
        if (user.getTotpSecret() == null) {
            throw badRequest("Start the setup first.");
        }
        if (!acceptTotp(user, code)) {
            throw badRequest("Invalid code.");
        }
        user.enableTotp();

        recoveryCodes.deleteAllOf(user.getId());
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            String raw = Totp.base32(randomBytes(10));
            recoveryCodes.save(new RecoveryCode(user.getId(), RefreshTokenService.sha256(raw)));
            codes.add(String.join("-", raw.split("(?<=\\G.{4})")));
        }
        refreshTokens.revokeAll(username);
        audit.recordSecurityEvent(username, "2fa_enabled", PATH + "/confirm", Map.of());
        return new RecoveryCodesResponse(codes);
    }

    @Transactional
    public void disable(String username, String password, String code) {
        User user = find(username);
        if (!user.isTotpEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-factor authentication is not enabled.");
        }
        requirePassword(user, password);
        if (!verify(user, code, PATH + "/disable")) {
            throw badRequest("Invalid code.");
        }
        user.disableTotp();
        recoveryCodes.deleteAllOf(user.getId());
        audit.recordSecurityEvent(username, "2fa_disabled", PATH + "/disable", Map.of());
    }

    // ── Login ────────────────────────────────────────────────────────────────

    /** Called after a correct password. The token only gives access to the second step. */
    public String startLogin(String username) {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
        withRedis(() -> {
            redis.opsForValue().set(loginKey(token), username, LOGIN_TTL);
            return null;
        });
        return token;
    }

    /** Checks the second step and returns the username. The token works once. */
    public String finishLogin(String token, String code) {
        String username = withRedis(() -> redis.opsForValue().get(loginKey(token)));
        if (username == null) {
            throw new BadCredentialsException("Two-factor login expired");
        }
        User user = users.findByUsername(username)
                .filter(User::isTotpEnabled)
                .orElseThrow(() -> new BadCredentialsException("Two-factor login no longer valid"));

        if (!verify(user, code, "/api/v1/auth/2fa/verify")) {
            throw new BadCredentialsException("Invalid two-factor code");
        }
        if (!Boolean.TRUE.equals(withRedis(() -> redis.delete(loginKey(token))))) {
            throw new BadCredentialsException("Two-factor login already used");
        }
        return username;
    }

    // ── Internals ────────────────────────────────────────────────────────────

    /**
     * Accepts a TOTP or a recovery code. Attempts are counted per user and before checking the code:
     * a new login or parallel requests do not give extra guesses.
     */
    private boolean verify(User user, String code, String path) {
        String key = ATTEMPTS_PREFIX + user.getId();
        long attempts = withRedis(() -> {
            Long count = redis.opsForValue().increment(key);
            // Also covers a counter that was left without an expiry, which would lock the user forever.
            if (redis.getExpire(key) < 0) {
                redis.expire(key, ATTEMPT_WINDOW);
            }
            return count;
        });
        if (attempts > MAX_ATTEMPTS) {
            Long ttl = withRedis(() -> redis.getExpire(key));
            throw new AccountLockedException(ttl != null && ttl > 0 ? ttl : ATTEMPT_WINDOW.toSeconds());
        }

        String clean = code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        boolean valid;
        if (clean.matches("[0-9]{6}")) {
            valid = acceptTotp(user, clean);
        } else {
            valid = recoveryCodes.consume(user.getId(), RefreshTokenService.sha256(clean)) == 1;
            if (valid) {
                audit.recordSecurityEvent(user.getUsername(), "2fa_recovery_code_used", path, Map.of());
            }
        }
        if (valid) {
            withRedis(() -> redis.delete(key));
        } else {
            audit.recordSecurityEvent(user.getUsername(), "2fa_failure", path, Map.of());
        }
        return valid;
    }

    private boolean acceptTotp(User user, String code) {
        byte[] secret = cipher.decrypt(user.getTotpSecret(), user.getUsername());
        OptionalLong step = Totp.matchingStep(secret, code, clock.instant());
        return step.isPresent() && users.consumeTotpStep(user.getId(), step.getAsLong()) == 1;
    }

    private void requirePassword(User user, String password) {
        String username = user.getUsername();
        if (loginAttempts.isLocked(username)) {
            throw new AccountLockedException(loginAttempts.getRetryAfterSeconds(username));
        }
        if (!passwordEncoder.matches(password, user.getPassword())) {
            loginAttempts.recordFailure(username);
            // 400 and not 401: the session is valid, so the frontend must not end it.
            throw badRequest("Current password is incorrect.");
        }
    }

    private static void requireDisabled(User user) {
        if (user.isTotpEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-factor authentication is already enabled.");
        }
    }

    private User find(String username) {
        return users.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found in database"));
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String loginKey(String token) {
        return LOGIN_PREFIX + RefreshTokenService.sha256(token);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static <T> T withRedis(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Two-factor authentication is temporarily unavailable.", e);
        }
    }
}
