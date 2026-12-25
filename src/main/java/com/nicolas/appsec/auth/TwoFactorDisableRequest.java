package com.nicolas.appsec.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TwoFactorDisableRequest(
        @NotBlank(message = "password is required") String password,
        @NotBlank(message = "code is required") @Size(max = 30, message = "code is too long") String code
) {}
