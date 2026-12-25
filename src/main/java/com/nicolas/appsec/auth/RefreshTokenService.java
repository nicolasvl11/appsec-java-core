package com.nicolas.appsec.auth;

import com.nicolas.appsec.ratelimit.TrustedProxyConfig;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class RefreshTokenService {

    static final long TTL_DAYS = 7;

    private static final int MAX_USER_AGENT = 255;

    private final RefreshTokenRepository repo;
    private final TrustedProxyConfig proxies;

    public RefreshTokenService(RefreshTokenRepository repo, TrustedProxyConfig proxies) {
        this.repo = repo;
        this.proxies = proxies;
    }

    /** Starts a new session. */
    @Transactional
    public String generate(String username) {
        repo.deleteExpiredByUsername(username, Instant.now());

        String raw = newToken();
        save(new RefreshToken(sha256(raw), username, newExpiry()));
        return raw;
    }

    /** Replaces the token of a session. The old one works only once, even with parallel requests. */
    @Transactional
    public String rotate(String rawToken) {
        String hash = sha256(rawToken);
        RefreshToken old = repo.findByTokenHash(hash)
                .orElseThrow(() -> new BadCredentialsException("Invalid or expired refresh token"));
        if (repo.consume(hash) != 1) {
            throw new BadCredentialsException("Invalid or expired refresh token");
        }

        String raw = newToken();
        save(old.next(sha256(raw), newExpiry()));
        return raw;
    }

    @Transactional(readOnly = true)
    public List<SessionResponse> activeSessions(String username) {
        return repo.findByUsernameAndRevokedFalseAndExpiresAtAfterOrderByCreatedAtDesc(username, Instant.now())
                .stream().map(SessionResponse::from).toList();
    }

    /** Closes one session of the user. Returns false if it is not an active session of that user. */
    @Transactional
    public boolean revokeSession(String username, UUID sessionId) {
        return repo.revokeSession(username, sessionId) > 0;
    }

    @Transactional
    public String verify(String rawToken) {
        String hash = sha256(rawToken);
        RefreshToken rt = repo.findByTokenHashAndRevokedFalse(hash)
                .orElseThrow(() -> new BadCredentialsException("Invalid or expired refresh token"));

        if (rt.getExpiresAt().isBefore(Instant.now())) {
            rt.revoke();
            throw new BadCredentialsException("Refresh token expired");
        }
        return rt.getUsername();
    }

    @Transactional
    public void revoke(String rawToken) {
        repo.findByTokenHash(sha256(rawToken)).ifPresent(RefreshToken::revoke);
    }

    /** Ends every session of the user, on all devices. */
    @Transactional
    public void revokeAll(String username) {
        repo.revokeAllByUsername(username);
    }

    private void save(RefreshToken token) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            String agent = request.getHeader("User-Agent");
            token.usedFrom(proxies.clientIp(request),
                    agent == null ? null : agent.substring(0, Math.min(agent.length(), MAX_USER_AGENT)));
        }
        repo.save(token);
    }

    private static String newToken() {
        return UUID.randomUUID() + "-" + UUID.randomUUID();
    }

    private static Instant newExpiry() {
        return Instant.now().plus(TTL_DAYS, ChronoUnit.DAYS);
    }

    static String sha256(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
