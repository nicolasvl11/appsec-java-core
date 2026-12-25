package com.nicolas.appsec.auth;

import java.time.Instant;
import java.util.UUID;

public record SessionResponse(UUID id, String ip, String userAgent, Instant startedAt, Instant lastUsedAt) {

    static SessionResponse from(RefreshToken token) {
        // The token is replaced on every refresh, so its creation is the last time the session was used.
        return new SessionResponse(token.getSessionId(), token.getIp(), token.getUserAgent(),
                token.getStartedAt(), token.getCreatedAt());
    }
}
