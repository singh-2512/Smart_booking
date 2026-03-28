package com.smartbooking.auth;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.outbox.EventTypes;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.persistence.ConstraintViolations;
import com.smartbooking.security.JwtTokenService;
import com.smartbooking.users.Role;
import com.smartbooking.users.User;
import com.smartbooking.users.UserRepository;
import com.smartbooking.users.UserResponse;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Registration, login, session refresh/logout, email verification and password reset
 * (AUTH-01…07, AUTH-11, SEC-17).
 *
 * <p>Enumeration safety: registration, login failures and forgot-password give the same
 * response whether or not the email has an account, and the expensive password hash runs on
 * every path. Emails that differ by account state (verification link, "you already have an
 * account", reset link) are produced asynchronously from outbox events, so even response
 * timing does not depend on them.
 */
@ApiProcess
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    static final String EMAIL_UNIQUE_CONSTRAINT = "users_email_unique";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final JwtTokenService tokens;
    private final RefreshTokenService refreshTokens;
    private final EmailTokenService emailTokens;
    private final AuditLog audit;
    private final Outbox outbox;
    private final TransactionTemplate transactions;
    private final Clock clock;
    /** Compared against when the email is unknown, so failed logins cost the same either way. */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
            JwtTokenService tokens, RefreshTokenService refreshTokens, EmailTokenService emailTokens, AuditLog audit,
            Outbox outbox, TransactionTemplate transactions, Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.emailTokens = emailTokens;
        this.audit = audit;
        this.outbox = outbox;
        this.transactions = transactions;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /** Access token for the response body plus the refresh token for the HttpOnly cookie. */
    public record SignedIn(AuthResponses.TokenResponse body, RefreshTokenService.Issued refresh) {
    }

    /**
     * Creates a customer account unless the email is already registered; the caller cannot
     * tell which happened. A new account gets a verification email; an existing account's
     * owner gets a "someone tried to register with your address" email. Two concurrent
     * registrations of one address are resolved by the unique constraint; the losing
     * transaction is rolled back and its integrity error handled outside it, because a
     * PostgreSQL transaction cannot continue after a failed statement.
     */
    public void register(RegisterRequest request) {
        String email = User.normaliseEmail(request.email());
        List<String> violations = passwordPolicy.violations(request.password(), email);
        if (!violations.isEmpty()) {
            throw ApiException.weakPassword(violations);
        }
        String hash = passwordEncoder.encode(request.password());
        try {
            transactions.executeWithoutResult(status -> {
                Optional<User> existing = users.findByEmail(email);
                if (existing.isPresent()) {
                    outbox.enqueue(EventTypes.REGISTRATION_ATTEMPTED_FOR_EXISTING_ACCOUNT, "user",
                            existing.get().getId(), Map.of("userId", existing.get().getId().toString()));
                    return;
                }
                User user = users.saveAndFlush(new User(email, request.displayName(), hash, Role.CUSTOMER));
                audit.record(user.getId(), AuditAction.USER_REGISTERED, "user", user.getId(), Map.of());
                outbox.enqueue(EventTypes.EMAIL_VERIFICATION_REQUESTED, "user", user.getId(),
                        Map.of("userId", user.getId().toString()));
            });
        } catch (DataIntegrityViolationException e) {
            if (!ConstraintViolations.violates(e, EMAIL_UNIQUE_CONSTRAINT)) {
                throw e;
            }
            log.debug("Concurrent registration for an existing email; treated as already registered");
        }
    }

    public SignedIn login(LoginRequest request, String userAgent) {
        String email = User.normaliseEmail(request.email());
        // A password longer than 72 bytes cannot match any stored hash (PasswordPolicy); skip BCrypt for it.
        boolean tooLong = request.password().getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_BCRYPT_BYTES;
        User user = users.findByEmail(email).orElse(null);
        boolean matches = !tooLong
                && passwordEncoder.matches(request.password(), user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches) {
            transactions.executeWithoutResult(status -> audit.record(user == null ? null : user.getId(),
                    AuditAction.LOGIN_FAILED, "user", user == null ? null : user.getId(), Map.of()));
            throw invalidCredentials();
        }
        return transactions.execute(status -> {
            RefreshTokenService.Issued refresh = refreshTokens.startSession(user.getId(), userAgent);
            audit.record(user.getId(), AuditAction.LOGIN_SUCCEEDED, "session", refresh.familyId(), Map.of());
            return signedIn(user, refresh);
        });
    }

    /** Exchanges a refresh token for a new access token and a rotated refresh token (AUTH-04). */
    public SignedIn refresh(String rawRefreshToken, String userAgent) {
        RefreshTokenService.Issued rotated = refreshTokens.rotate(rawRefreshToken, userAgent)
                .orElseThrow(() -> new ApiException(ProblemType.AUTHENTICATION_REQUIRED,
                        "Your session has ended. Sign in again."));
        User user = users.findById(rotated.userId()).orElseThrow(() -> new ApiException(
                ProblemType.AUTHENTICATION_REQUIRED, "Your session has ended. Sign in again."));
        return signedIn(user, rotated);
    }

    public void logout(String rawRefreshToken) {
        refreshTokens.revokeSessionOf(rawRefreshToken);
    }

    /** AUTH-06. Generic failure for unknown, used or expired tokens. */
    public UserResponse verifyEmail(String rawToken) {
        return transactions.execute(status -> {
            UUID userId = emailTokens.consume(EmailTokenService.Purpose.EMAIL_VERIFICATION, rawToken)
                    .orElseThrow(AuthService::invalidToken);
            User user = users.findById(userId).orElseThrow(AuthService::invalidToken);
            if (!user.isEmailVerified()) {
                user.markEmailVerified(clock.instant());
                audit.record(user.getId(), AuditAction.EMAIL_VERIFIED, "user", user.getId(), Map.of());
            }
            return UserResponse.from(user);
        });
    }

    /** Sends a new verification link to a signed-in, still unverified user. */
    public void resendVerification(UUID userId) {
        transactions.executeWithoutResult(status -> users.findById(userId)
                .filter(user -> !user.isEmailVerified())
                .ifPresent(user -> outbox.enqueue(EventTypes.EMAIL_VERIFICATION_REQUESTED, "user", user.getId(),
                        Map.of("userId", user.getId().toString()))));
    }

    /** AUTH-07: always succeeds from the caller's view; a reset link is emailed only to existing accounts. */
    public void forgotPassword(String email) {
        String normalised = User.normaliseEmail(email);
        transactions.executeWithoutResult(status -> users.findByEmail(normalised).ifPresent(user -> {
            audit.record(user.getId(), AuditAction.PASSWORD_RESET_REQUESTED, "user", user.getId(), Map.of());
            outbox.enqueue(EventTypes.PASSWORD_RESET_REQUESTED, "user", user.getId(),
                    Map.of("userId", user.getId().toString()));
        }));
    }

    /**
     * Sets a new password from a reset link. All outstanding reset links and every session of
     * the account are invalidated: whoever triggered the reset may have been an attacker who
     * already had a session.
     */
    public void resetPassword(String rawToken, String newPassword) {
        transactions.executeWithoutResult(status -> {
            UUID userId = emailTokens.consume(EmailTokenService.Purpose.PASSWORD_RESET, rawToken)
                    .orElseThrow(AuthService::invalidToken);
            User user = users.findById(userId).orElseThrow(AuthService::invalidToken);
            List<String> violations = passwordPolicy.violations(newPassword, user.getEmail());
            if (!violations.isEmpty()) {
                throw ApiException.weakPassword(violations);
            }
            user.changePasswordHash(passwordEncoder.encode(newPassword));
            // Possession of the emailed link proves control of the address.
            user.markEmailVerified(clock.instant());
            emailTokens.consumeAll(EmailTokenService.Purpose.PASSWORD_RESET, user.getId());
            refreshTokens.revokeAllSessions(user.getId(), null, "PASSWORD_RESET");
            audit.record(user.getId(), AuditAction.PASSWORD_RESET_COMPLETED, "user", user.getId(), Map.of());
        });
    }

    private SignedIn signedIn(User user, RefreshTokenService.Issued refresh) {
        JwtTokenService.IssuedToken token = tokens.issueAccessToken(user, refresh.familyId());
        return new SignedIn(new AuthResponses.TokenResponse(token.value(), "Bearer", token.expiresInSeconds(),
                UserResponse.from(user)), refresh);
    }

    private static ApiException invalidCredentials() {
        return new ApiException(ProblemType.INVALID_CREDENTIALS, "The email address or password is incorrect.");
    }

    private static ApiException invalidToken() {
        return new ApiException(ProblemType.INVALID_TOKEN, "This link is invalid or has expired. Request a new one.");
    }
}
