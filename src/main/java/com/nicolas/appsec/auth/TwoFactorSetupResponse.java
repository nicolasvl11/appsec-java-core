package com.nicolas.appsec.auth;

public record TwoFactorSetupResponse(String secret, String otpauthUri) {}
