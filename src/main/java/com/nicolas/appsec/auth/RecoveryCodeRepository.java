package com.nicolas.appsec.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface RecoveryCodeRepository extends JpaRepository<RecoveryCode, Long> {

    /** Deletes the code and returns 1 if it existed, so two requests cannot both use it. */
    @Transactional
    @Modifying
    @Query("DELETE FROM RecoveryCode c WHERE c.userId = :userId AND c.codeHash = :hash")
    int consume(@Param("userId") Long userId, @Param("hash") String hash);

    @Transactional
    @Modifying
    @Query("DELETE FROM RecoveryCode c WHERE c.userId = :userId")
    void deleteAllOf(@Param("userId") Long userId);
}
