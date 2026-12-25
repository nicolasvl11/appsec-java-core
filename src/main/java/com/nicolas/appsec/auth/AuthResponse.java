package com.nicolas.appsec.auth;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Result of a login. When the account uses two-factor authentication, a correct password returns
 * only {@code twoFactorToken}, which has to be exchanged together with a code for the real tokens.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AuthResponse(String token, String refreshToken, String username, String role,
                           String twoFactorToken) {

    public AuthResponse(String token, String refreshToken, String username, String role) {
        this(token, refreshToken, username, role, null);
    }

    static AuthResponse twoFactorRequired(String twoFactorToken) {
        return new AuthResponse(null, null, null, null, twoFactorToken);
    }
}
