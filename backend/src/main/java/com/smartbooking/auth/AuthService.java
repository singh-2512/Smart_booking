package com.smartbooking.auth;

import com.smartbooking.security.JwtTokenService;
import com.smartbooking.users.Role;
import com.smartbooking.users.User;
import com.smartbooking.users.UserRepository;
import com.smartbooking.users.UserResponse;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Registration and login (AUTH-01, AUTH-02, AUTH-03).
 *
 * <p>Both operations are designed not to reveal whether an email address has an account
 * (SEC-17): responses are identical, and the expensive password hash runs on every path.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    static final String EMAIL_UNIQUE_CONSTRAINT = "users_email_unique";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final JwtTokenService tokens;
    private final TransactionTemplate transactions;
    /** Compared against when the email is unknown, so failed logins cost the same either way. */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
            JwtTokenService tokens, TransactionTemplate transactions) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.tokens = tokens;
        this.transactions = transactions;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * Creates a customer account unless the email is already registered; the caller cannot
     * tell which happened. Two concurrent registrations of one address both pass the
     * existence check; the unique constraint lets exactly one insert commit. The losing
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
                if (users.findByEmail(email).isEmpty()) {
                    users.saveAndFlush(new User(email, request.displayName(), hash, Role.CUSTOMER));
                }
            });
        } catch (DataIntegrityViolationException e) {
            if (!violates(e, EMAIL_UNIQUE_CONSTRAINT)) {
                throw e;
            }
            log.debug("Concurrent registration for an existing email; treated as already registered");
        }
        // AUTH-T003: notify the owner of an existing account and send the verification email via the outbox.
    }

    public AuthResponses.TokenResponse login(LoginRequest request) {
        String email = User.normaliseEmail(request.email());
        if (request.password().getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_BCRYPT_BYTES) {
            // No stored password can be this long (PasswordPolicy), so it cannot match.
            throw invalidCredentials();
        }
        User user = users.findByEmail(email).orElse(null);
        boolean matches = passwordEncoder.matches(request.password(), user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw invalidCredentials();
        }
        JwtTokenService.IssuedToken token = tokens.issueAccessToken(user);
        return new AuthResponses.TokenResponse(token.value(), "Bearer", token.expiresInSeconds(), UserResponse.from(user));
    }

    private static ApiException invalidCredentials() {
        return new ApiException(ProblemType.INVALID_CREDENTIALS, "The email address or password is incorrect.");
    }

    static boolean violates(Throwable error, String constraintName) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && constraintName.equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }
}
