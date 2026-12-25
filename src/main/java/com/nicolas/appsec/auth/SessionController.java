package com.nicolas.appsec.auth;

import com.nicolas.appsec.audit.AuditEventService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/users/me/sessions")
@Tag(name = "Sessions", description = "Devices where the current user is logged in")
public class SessionController {

    private final RefreshTokenService refreshTokens;
    private final AuditEventService audit;

    public SessionController(RefreshTokenService refreshTokens, AuditEventService audit) {
        this.refreshTokens = refreshTokens;
        this.audit = audit;
    }

    @GetMapping
    @Operation(summary = "List own active sessions", description = "Most recently used first.")
    public List<SessionResponse> list(@AuthenticationPrincipal UserDetails principal) {
        return refreshTokens.activeSessions(principal.getUsername());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Close one of the own sessions",
            description = "Its refresh token stops working. Its access token lasts until it expires, 15 minutes at most.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Session closed"),
            @ApiResponse(responseCode = "404", description = "Not an active session of this user")
    })
    public void revoke(@AuthenticationPrincipal UserDetails principal, @PathVariable UUID id) {
        if (!refreshTokens.revokeSession(principal.getUsername(), id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found.");
        }
        audit.recordSecurityEvent(principal.getUsername(), "session_revoked",
                "/api/v1/users/me/sessions", Map.of("session", id.toString()));
    }
}
