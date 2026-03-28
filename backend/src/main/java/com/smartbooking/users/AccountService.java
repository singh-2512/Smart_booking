package com.smartbooking.users;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.auth.PasswordPolicy;
import com.smartbooking.auth.RefreshTokenService;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** The signed-in user's own account: profile, password and sessions (AUTH-09). */
@ApiProcess
@Service
public class AccountService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final RefreshTokenService refreshTokens;
    private final AuditLog audit;
    private final TransactionTemplate transactions;

    public AccountService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
            RefreshTokenService refreshTokens, AuditLog audit, TransactionTemplate transactions) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.refreshTokens = refreshTokens;
        this.audit = audit;
        this.transactions = transactions;
    }

    public UserResponse me(UUID userId) {
        return UserResponse.from(load(userId));
    }

    public UserResponse rename(UUID userId, String displayName) {
        return transactions.execute(status -> {
            User user = load(userId);
            user.rename(displayName);
            return UserResponse.from(user);
        });
    }

    /**
     * Changes the password after re-checking the current one, and signs out every other
     * session — a stolen session should not survive the owner changing their password.
     */
    public void changePassword(UUID userId, UUID currentSessionId, String currentPassword, String newPassword) {
        transactions.executeWithoutResult(status -> {
            User user = load(userId);
            if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
                throw new ApiException(ProblemType.INVALID_CREDENTIALS, "The current password is incorrect.");
            }
            List<String> violations = passwordPolicy.violations(newPassword, user.getEmail());
            if (!violations.isEmpty()) {
                throw ApiException.weakPassword(violations);
            }
            user.changePasswordHash(passwordEncoder.encode(newPassword));
            int revoked = refreshTokens.revokeAllSessions(userId, currentSessionId, "PASSWORD_CHANGED");
            audit.record(userId, AuditAction.PASSWORD_CHANGED, "user", userId, Map.of("otherSessionsRevoked", revoked));
        });
    }

    public List<RefreshTokenService.Session> sessions(UUID userId) {
        return refreshTokens.activeSessions(userId);
    }

    public void revokeSession(UUID userId, UUID sessionId) {
        transactions.executeWithoutResult(status -> {
            if (!refreshTokens.revokeFamilyOfUser(userId, sessionId, "USER_REVOKED")) {
                throw new ApiException(ProblemType.NOT_FOUND, "Session not found.");
            }
            audit.record(userId, AuditAction.SESSION_REVOKED, "session", sessionId, Map.of());
        });
    }

    /** "Sign out everywhere", including this session. */
    public void revokeAllSessions(UUID userId) {
        transactions.executeWithoutResult(status -> {
            int revoked = refreshTokens.revokeAllSessions(userId, null, "USER_REVOKED_ALL");
            audit.record(userId, AuditAction.SESSION_REVOKED, "user", userId, Map.of("sessions", revoked));
        });
    }

    private User load(UUID userId) {
        return users.findById(userId).orElseThrow(() -> new ApiException(ProblemType.AUTHENTICATION_REQUIRED,
                "The account for this token no longer exists."));
    }
}
