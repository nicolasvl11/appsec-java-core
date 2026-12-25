package com.nicolas.appsec.auth;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "username", nullable = false, length = 50)
    private String username;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "revoked", nullable = false)
    private boolean revoked = false;

    /** Stays the same while the token rotates. */
    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId = UUID.randomUUID();

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt = createdAt;

    @Column(name = "ip", length = 45)
    private String ip;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    protected RefreshToken() {}

    public RefreshToken(String tokenHash, String username, Instant expiresAt) {
        this.tokenHash = tokenHash;
        this.username  = username;
        this.expiresAt = expiresAt;
    }

    /** The token that replaces this one in the same session. */
    RefreshToken next(String newHash, Instant newExpiresAt) {
        RefreshToken next = new RefreshToken(newHash, username, newExpiresAt);
        next.sessionId = sessionId;
        next.startedAt = startedAt;
        return next;
    }

    void usedFrom(String ip, String userAgent) {
        this.ip = ip;
        this.userAgent = userAgent;
    }

    public UUID getSessionId()    { return sessionId; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public String getIp()         { return ip; }
    public String getUserAgent()  { return userAgent; }
    public String getTokenHash()  { return tokenHash; }
    public String getUsername()   { return username; }
    public Instant getExpiresAt() { return expiresAt; }
    public boolean isRevoked()    { return revoked; }

    public void revoke() { this.revoked = true; }
}
