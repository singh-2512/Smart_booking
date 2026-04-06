package com.smartbooking.auth;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.ratelimit.RateLimited;
import com.smartbooking.ratelimit.RateLimitedException;
import com.smartbooking.ratelimit.RateLimiter;
import com.smartbooking.security.CsrfGuard;
import com.smartbooking.users.User;
import com.smartbooking.users.UserResponse;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.Problems;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication endpoints. HTTP concerns only — cookies, headers and status codes; rules
 * live in {@link AuthService}.
 *
 * <p>The refresh token travels only in an {@code HttpOnly; Secure; SameSite=Strict} cookie
 * scoped to {@code /api/v1/auth}: JavaScript cannot read it, it is not sent to any other API
 * path, and the SPA keeps the short-lived access token in memory (AUTH-11).
 */
@ApiProcess
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    static final String COOKIE_PATH = "/api/v1/auth";

    private final AuthService authService;
    private final AuthProperties properties;
    private final CsrfGuard csrfGuard;
    private final RateLimiter rateLimiter;

    public AuthController(AuthService authService, AuthProperties properties, CsrfGuard csrfGuard,
            RateLimiter rateLimiter) {
        this.authService = authService;
        this.properties = properties;
        this.csrfGuard = csrfGuard;
        this.rateLimiter = rateLimiter;
    }

    public record VerifyEmailRequest(@NotBlank @Size(max = 100) String token) {
    }

    public record ForgotPasswordRequest(@NotBlank @Email @Size(max = 254) String email) {

        public ForgotPasswordRequest {
            email = email == null ? null : email.strip();
        }
    }

    public record ResetPasswordRequest(@NotBlank @Size(max = 100) String token, @NotNull String newPassword) {

        @Override
        public String toString() {
            return "ResetPasswordRequest[token=***, newPassword=***]";
        }
    }

    /** 202: the account may or may not have been created; see {@link AuthResponses.RegistrationAccepted}. */
    @SecurityRequirements // public: no bearer token
    @RateLimited("register-ip")
    @PostMapping("/register")
    public ResponseEntity<AuthResponses.RegistrationAccepted> register(@Valid @RequestBody RegisterRequest request) {
        authService.register(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(AuthResponses.RegistrationAccepted.INSTANCE);
    }

    @SecurityRequirements // public: no bearer token
    @RateLimited("login-ip")
    @PostMapping("/login")
    public ResponseEntity<AuthResponses.TokenResponse> login(@Valid @RequestBody LoginRequest request,
            HttpServletRequest http) {
        requireWithinLimit("login-account", request.email());
        return tokenResponse(authService.login(request, http.getHeader(HttpHeaders.USER_AGENT)));
    }

    /** Cookie-authenticated: CSRF/Origin checks apply. Rotates the refresh token. */
    @SecurityRequirements // public: no bearer token
    @RateLimited("refresh-ip")
    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(HttpServletRequest http) {
        csrfGuard.verify(http);
        try {
            return tokenResponse(authService.refresh(refreshCookie(http), http.getHeader(HttpHeaders.USER_AGENT)));
        } catch (ApiException e) {
            // A dead session should not keep sending its cookie: answer the problem and clear it.
            ProblemDetail problem = Problems.of(e.problemType(), e.getMessage(), http.getRequestURI(), e.properties());
            return ResponseEntity.status(problem.getStatus())
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header(HttpHeaders.SET_COOKIE, clearCookie().toString())
                    .body(problem);
        }
    }

    /** Cookie-authenticated: CSRF/Origin checks apply. Always clears the cookie. */
    @SecurityRequirements // public: no bearer token
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest http) {
        csrfGuard.verify(http);
        authService.logout(refreshCookie(http));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, clearCookie().toString()).build();
    }

    @SecurityRequirements // public: no bearer token
    @RateLimited("email-token-ip")
    @PostMapping("/verify-email")
    public UserResponse verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        return authService.verifyEmail(request.token());
    }

    /** Signed-in, unverified users ask for a new link. */
    @RateLimited(value = "resend-verification-user", by = RateLimited.By.USER)
    @PostMapping("/resend-verification")
    public ResponseEntity<Void> resendVerification(@AuthenticationPrincipal Jwt jwt) {
        authService.resendVerification(UUID.fromString(jwt.getSubject()));
        return ResponseEntity.accepted().build();
    }

    /** 202 whether or not the address has an account (SEC-17). */
    @SecurityRequirements // public: no bearer token
    @RateLimited("password-reset-ip")
    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        requireWithinLimit("password-reset-account", request.email());
        authService.forgotPassword(request.email());
        return ResponseEntity.accepted().build();
    }

    @SecurityRequirements // public: no bearer token
    @RateLimited("email-token-ip")
    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.resetPassword(request.token(), request.newPassword());
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, clearCookie().toString()).build();
    }

    /**
     * Per-account limit keyed by the normalised address in the body, after the per-address limit.
     * Applied whether or not the account exists, so the response reveals nothing (SEC-17).
     */
    private void requireWithinLimit(String rule, String email) {
        RateLimiter.Decision decision = rateLimiter.check(rule, "account:" + User.normaliseEmail(email));
        if (!decision.allowed()) {
            throw new RateLimitedException(decision.retryAfter());
        }
    }

    private ResponseEntity<AuthResponses.TokenResponse> tokenResponse(AuthService.SignedIn signedIn) {
        Duration maxAge = Duration.between(Instant.now(), signedIn.refresh().expiresAt());
        ResponseCookie cookie = baseCookie(signedIn.refresh().rawToken()).maxAge(maxAge).build();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(signedIn.body());
    }

    private ResponseCookie.ResponseCookieBuilder baseCookie(String value) {
        return ResponseCookie.from(properties.refresh().cookieName(), value)
                .httpOnly(true)
                .secure(properties.refresh().cookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH);
    }

    ResponseCookie clearCookie() {
        return baseCookie("").maxAge(Duration.ZERO).build();
    }

    private String refreshCookie(HttpServletRequest http) {
        Cookie[] cookies = http.getCookies();
        if (cookies == null) {
            return null;
        }
        return Arrays.stream(cookies)
                .filter(c -> properties.refresh().cookieName().equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .orElse(null);
    }
}
