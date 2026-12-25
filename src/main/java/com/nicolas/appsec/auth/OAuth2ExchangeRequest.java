package com.nicolas.appsec.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OAuth2ExchangeRequest(
        @NotBlank(message = "code is required")
        @Size(max = 100, message = "code is too long")
        String code
) {}
