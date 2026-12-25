package com.nicolas.appsec.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record TwoFactorConfirmRequest(
        @NotBlank(message = "code is required")
        @Pattern(regexp = "[0-9]{6}", message = "code must have 6 digits")
        String code
) {}
