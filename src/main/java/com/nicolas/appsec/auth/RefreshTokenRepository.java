package com.nicolas.appsec.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenHashAndRevokedFalse(String tokenHash);

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    List<RefreshToken> findByUsernameAndRevokedFalseAndExpiresAtAfterOrderByCreatedAtDesc(String username, Instant now);

    /** Returns 1 for the first request that uses the token and 0 for the others. */
    @Modifying
    @Query("UPDATE RefreshToken rt SET rt.revoked = true WHERE rt.tokenHash = :hash AND rt.revoked = false")
    int consume(@Param("hash") String hash);

    @Modifying
    @Query("""
            UPDATE RefreshToken rt SET rt.revoked = true
            WHERE rt.username = :username AND rt.sessionId = :sessionId AND rt.revoked = false
            """)
    int revokeSession(@Param("username") String username, @Param("sessionId") UUID sessionId);

    @Modifying
    @Query("DELETE FROM RefreshToken rt WHERE rt.username = :username AND rt.expiresAt < :now")
    void deleteExpiredByUsername(@Param("username") String username, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE RefreshToken rt SET rt.revoked = true WHERE rt.username = :username AND rt.revoked = false")
    void revokeAllByUsername(@Param("username") String username);
}
