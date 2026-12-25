package com.nicolas.appsec.auth;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * One-time codes that hand an OAuth2 login over to the frontend.
 *
 * <p>URLs end up in browser history and server logs, so the redirect carries a code that works once
 * and expires in a minute, instead of the tokens themselves.
 */
@Service
public class OAuth2LoginCodeService {

    static final Duration TTL = Duration.ofSeconds(60);
    private static final String PREFIX = "oauth2:code:";

    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public OAuth2LoginCodeService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String issue(String username) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(key(code), username, TTL);
        return code;
    }

    /** Returns the username and invalidates the code in one atomic step. */
    public String redeem(String code) {
        String username;
        try {
            username = redis.opsForValue().getAndDelete(key(code));
        } catch (DataAccessException e) {
            throw new BadCredentialsException("Login code could not be verified", e);
        }
        if (username == null) {
            throw new BadCredentialsException("Invalid or expired login code");
        }
        return username;
    }

    private static String key(String code) {
        return PREFIX + RefreshTokenService.sha256(code);
    }
}
