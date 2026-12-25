package com.nicolas.appsec.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me/2fa")
@Tag(name = "Two-factor authentication", description = "Second login step with an authenticator app")
public class TwoFactorController {

    private final TwoFactorService twoFactor;

    public TwoFactorController(TwoFactorService twoFactor) {
        this.twoFactor = twoFactor;
    }

    @PostMapping("/setup")
    @Operation(summary = "Create a secret for the authenticator app",
            description = "Has no effect on login until a code is confirmed.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Secret and otpauth URI"),
            @ApiResponse(responseCode = "400", description = "Wrong password, or an OAuth2 account"),
            @ApiResponse(responseCode = "409", description = "Already enabled"),
            @ApiResponse(responseCode = "503", description = "Not configured on this server")
    })
    public TwoFactorSetupResponse setup(@AuthenticationPrincipal UserDetails principal,
                                        @Valid @RequestBody TwoFactorSetupRequest request) {
        return twoFactor.setup(principal.getUsername(), request.password());
    }

    @PostMapping("/confirm")
    @Operation(summary = "Enable two-factor authentication",
            description = "Returns the recovery codes, which are shown only once, and revokes all refresh tokens.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Enabled"),
            @ApiResponse(responseCode = "400", description = "Invalid code, or setup not started"),
            @ApiResponse(responseCode = "409", description = "Already enabled")
    })
    public RecoveryCodesResponse confirm(@AuthenticationPrincipal UserDetails principal,
                                         @Valid @RequestBody TwoFactorConfirmRequest request) {
        return twoFactor.confirm(principal.getUsername(), request.code());
    }

    @PostMapping("/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Disable two-factor authentication",
            description = "Needs the password and a code from the app or a recovery code.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Disabled"),
            @ApiResponse(responseCode = "400", description = "Wrong password or code"),
            @ApiResponse(responseCode = "423", description = "Too many attempts")
    })
    public void disable(@AuthenticationPrincipal UserDetails principal,
                        @Valid @RequestBody TwoFactorDisableRequest request) {
        twoFactor.disable(principal.getUsername(), request.password(), request.code());
    }
}
