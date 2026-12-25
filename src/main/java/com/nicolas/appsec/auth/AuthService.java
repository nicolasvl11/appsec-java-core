package com.nicolas.appsec.auth;

import com.nicolas.appsec.audit.AuditEventService;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class AuthService implements UserDetailsService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginAttemptService loginAttemptService;
    private final RefreshTokenService refreshTokenService;
    private final AuditEventService auditService;
    private final OAuth2LoginCodeService loginCodeService;
    private final BreachedPasswordService breachedPasswordService;
    private final TwoFactorService twoFactorService;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            LoginAttemptService loginAttemptService,
            RefreshTokenService refreshTokenService,
            AuditEventService auditService,
            OAuth2LoginCodeService loginCodeService,
            BreachedPasswordService breachedPasswordService,
            TwoFactorService twoFactorService
    ) {
        this.userRepository      = userRepository;
        this.passwordEncoder     = passwordEncoder;
        this.jwtService          = jwtService;
        this.loginAttemptService = loginAttemptService;
        this.refreshTokenService = refreshTokenService;
        this.auditService        = auditService;
        this.loginCodeService    = loginCodeService;
        this.breachedPasswordService = breachedPasswordService;
        this.twoFactorService    = twoFactorService;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("User not found: " + username));
    }

    public AuthResponse register(RegisterRequest request) {
        if (userRepository.existsByUsername(request.username())) {
            throw new UsernameAlreadyExistsException(request.username());
        }
        breachedPasswordService.rejectIfBreached(request.password());

        User user = new User(request.username(), passwordEncoder.encode(request.password()), Role.USER);
        userRepository.save(user);

        auditService.recordSecurityEvent(request.username(), "register", "/api/v1/auth/register", Map.of());

        String access  = jwtService.generateToken(user.getUsername(), user.getRole().name());
        String refresh = refreshTokenService.generate(user.getUsername());
        return new AuthResponse(access, refresh, user.getUsername(), user.getRole().name());
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        if (loginAttemptService.isLocked(request.username())) {
            throw new AccountLockedException(loginAttemptService.getRetryAfterSeconds(request.username()));
        }

        User user = userRepository.findByUsername(request.username()).orElse(null);

        if (user == null || !passwordEncoder.matches(request.password(), user.getPassword())) {
            loginAttemptService.recordFailure(request.username());
            auditService.recordSecurityEvent(request.username(), "login_failure", "/api/v1/auth/login",
                    Map.of("reason", "invalid_credentials"));
            if (loginAttemptService.isLocked(request.username())) {
                throw new AccountLockedException(loginAttemptService.getRetryAfterSeconds(request.username()));
            }
            throw new BadCredentialsException("Invalid credentials");
        }

        if (!user.isEnabled()) {
            auditService.recordSecurityEvent(request.username(), "login_failure", "/api/v1/auth/login",
                    Map.of("reason", "account_disabled"));
            throw new DisabledException("Account is disabled");
        }

        loginAttemptService.reset(request.username());

        if (user.isTotpEnabled()) {
            return AuthResponse.twoFactorRequired(twoFactorService.startLogin(user.getUsername()));
        }
        user.recordLogin();
        userRepository.save(user);
        auditService.recordSecurityEvent(request.username(), "login_success", "/api/v1/auth/login", Map.of());

        String access  = jwtService.generateToken(user.getUsername(), user.getRole().name());
        String refresh = refreshTokenService.generate(user.getUsername());
        return new AuthResponse(access, refresh, user.getUsername(), user.getRole().name());
    }

    /** Second step of a login with two-factor authentication. */
    public AuthResponse loginWithTwoFactor(String twoFactorToken, String code) {
        String username = twoFactorService.finishLogin(twoFactorToken, code);
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        // The account may have been disabled between the two steps.
        if (!user.isEnabled()) {
            throw new DisabledException("Account is disabled");
        }

        user.recordLogin();
        userRepository.save(user);
        auditService.recordSecurityEvent(username, "login_success", "/api/v1/auth/2fa/verify",
                Map.of("two_factor", true));

        String access  = jwtService.generateToken(username, user.getRole().name());
        String refresh = refreshTokenService.generate(username);
        return new AuthResponse(access, refresh, username, user.getRole().name());
    }

    @Transactional
    public AuthResponse loginWithOAuth2Code(String code) {
        User user = userRepository.findByUsername(loginCodeService.redeem(code))
                .orElseThrow(() -> new BadCredentialsException("User not found"));
        if (!user.isEnabled()) {
            throw new DisabledException("Account is disabled");
        }

        user.recordLogin();
        auditService.recordSecurityEvent(user.getUsername(), "login_success", "/api/v1/auth/oauth2/exchange",
                Map.of("provider", user.getProvider()));

        String access  = jwtService.generateToken(user.getUsername(), user.getRole().name());
        String refresh = refreshTokenService.generate(user.getUsername());
        return new AuthResponse(access, refresh, user.getUsername(), user.getRole().name());
    }

    /**
     * Revokes refresh tokens on logout. With a valid access token, every session of the user ends.
     * If the access token already expired, the refresh token itself identifies the session to end.
     */
    public void logout(String username, String rawRefreshToken) {
        if (username != null) {
            refreshTokenService.revokeAll(username);
        }
        if (rawRefreshToken != null) {
            refreshTokenService.revoke(rawRefreshToken);
        }
    }

    public AuthResponse refresh(String rawRefreshToken) {
        String username = refreshTokenService.verify(rawRefreshToken);
        refreshTokenService.revoke(rawRefreshToken);

        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BadCredentialsException("User not found"));

        if (!user.isEnabled()) {
            throw new DisabledException("Account is disabled");
        }

        auditService.recordSecurityEvent(username, "token_refresh", "/api/v1/auth/refresh", Map.of());

        String newAccess   = jwtService.generateToken(username, user.getRole().name());
        String newRefresh  = refreshTokenService.generate(username);
        return new AuthResponse(newAccess, newRefresh, username, user.getRole().name());
    }
}
