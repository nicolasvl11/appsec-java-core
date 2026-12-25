package com.nicolas.appsec.ratelimit;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Set;

public record TrustedProxyConfig(Set<String> trustedProxyIps) {

    public boolean isTrusted(String remoteAddr) {
        return remoteAddr != null && trustedProxyIps.contains(remoteAddr);
    }

    /** The address of the client. X-Forwarded-For only counts when a trusted proxy sends it. */
    public String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();

        String xff = request.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank() || !isTrusted(remote)) {
            return remote;
        }

        String ip = xff.split(",")[0].trim();
        return ip.matches("^[0-9a-fA-F:.]{1,45}$") ? ip : remote;
    }
}
