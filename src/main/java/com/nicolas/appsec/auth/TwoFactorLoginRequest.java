package com.nicolas.appsec.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TwoFactorLoginRequest(
        @NotBlank(message = "twoFactorToken is required")
        @Size(max = 100, message = "twoFactorToken is too long")
        String twoFactorToken,

        @NotBlank(message = "code is required")
        @Size(max = 30, message = "code is too long")
        String code
) {}
