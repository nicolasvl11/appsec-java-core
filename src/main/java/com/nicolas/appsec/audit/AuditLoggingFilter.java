package com.nicolas.appsec.audit;

import com.nicolas.appsec.observability.SecurityMetrics;
import com.nicolas.appsec.ratelimit.TrustedProxyConfig;
import com.nicolas.appsec.security.RequestIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;

public class AuditLoggingFilter extends OncePerRequestFilter {

    private final AuditEventService service;
    private final TrustedProxyConfig trustedProxyConfig;
    private final SecurityMetrics metrics;

    public AuditLoggingFilter(AuditEventService service, TrustedProxyConfig trustedProxyConfig,
                               SecurityMetrics metrics) {
        this.service = service;
        this.trustedProxyConfig = trustedProxyConfig;
        this.metrics = metrics;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        long start = System.currentTimeMillis();
        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);

        try {
            chain.doFilter(request, wrapped);
        } finally {
            long durationMs = System.currentTimeMillis() - start;

            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            String actor = "anonymous";
            if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
                actor = auth.getName();
            }

            String ip = trustedProxyConfig.clientIp(request);
            String requestId = (String) request.getAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE);

            metrics.incrementHttpRequests();
            if (wrapped.getStatus() == 401) {
                metrics.incrementAuthFailures();
            }

            boolean semanticRecorded = Boolean.TRUE.equals(
                    request.getAttribute(AuditEventService.SEMANTIC_EVENT_ATTR));
            if (!semanticRecorded) {
                service.recordHttpEvent(
                        actor,
                        request.getMethod(),
                        request.getRequestURI(),
                        wrapped.getStatus(),
                        ip,
                        request.getHeader("User-Agent"),
                        durationMs,
                        requestId
                );
            }

            wrapped.copyBodyToResponse();
        }
    }
}