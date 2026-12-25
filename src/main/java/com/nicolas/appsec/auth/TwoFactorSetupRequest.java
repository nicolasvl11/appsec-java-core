package com.nicolas.appsec.auth;

import jakarta.validation.constraints.NotBlank;

public record TwoFactorSetupRequest(@NotBlank(message = "password is required") String password) {}
