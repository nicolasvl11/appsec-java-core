package com.nicolas.appsec.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);
    boolean existsByUsername(String username);
    Optional<User> findByProviderAndProviderUserId(String provider, String providerUserId);

    /** Returns 1 the first time a TOTP step is used and 0 for a repeated or older one. */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE users SET totp_last_step = :step
            WHERE id = :id AND (totp_last_step IS NULL OR totp_last_step < :step)
            """, nativeQuery = true)
    int consumeTotpStep(@Param("id") Long id, @Param("step") long step);
}
