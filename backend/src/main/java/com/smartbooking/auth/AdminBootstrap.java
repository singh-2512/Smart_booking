package com.smartbooking.auth;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.config.AppProperties;
import com.smartbooking.config.RuntimeRole;
import com.smartbooking.users.Role;
import com.smartbooking.users.User;
import com.smartbooking.users.UserRepository;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the first administrator from secure configuration (AUTH-14): set
 * {@code ADMIN_BOOTSTRAP_EMAIL} and {@code ADMIN_BOOTSTRAP_PASSWORD} (from Secrets Manager in
 * AWS) for one deployment. There is no default password: with either value unset nothing
 * happens. An existing account with that email is never modified, so a restart cannot reset a
 * password that has since been changed. The password must pass the normal password policy.
 */
@ApiProcess
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AuthProperties authProperties;
    private final AppProperties appProperties;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public AdminBootstrap(AuthProperties authProperties, AppProperties appProperties, UserRepository users,
            PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy, AuditLog audit,
            TransactionTemplate transactions, Clock clock) {
        this.authProperties = authProperties;
        this.appProperties = appProperties;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.audit = audit;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        AuthProperties.AdminBootstrap config = authProperties.adminBootstrap();
        if (!config.enabled() || appProperties.runtime().role() != RuntimeRole.API) {
            return;
        }
        bootstrap(config);
    }

    /** Returns true if an administrator was created. */
    boolean bootstrap(AuthProperties.AdminBootstrap config) {
        String email = User.normaliseEmail(config.email());
        List<String> violations = passwordPolicy.violations(config.password(), email);
        if (!violations.isEmpty()) {
            throw new IllegalStateException("ADMIN_BOOTSTRAP_PASSWORD does not meet the password policy: " + violations);
        }
        Boolean created = transactions.execute(status -> {
            if (users.findByEmail(email).isPresent()) {
                return false;
            }
            String name = config.displayName() == null || config.displayName().isBlank() ? "Administrator"
                    : config.displayName();
            User admin = new User(email, name, passwordEncoder.encode(config.password()), Role.ADMIN);
            admin.markEmailVerified(clock.instant());
            users.saveAndFlush(admin);
            audit.record(null, AuditAction.ADMIN_BOOTSTRAPPED, "user", admin.getId(), Map.of());
            return true;
        });
        if (Boolean.TRUE.equals(created)) {
            log.info("Bootstrap administrator created");
        } else {
            log.info("Bootstrap administrator already exists; left unchanged");
        }
        return Boolean.TRUE.equals(created);
    }
}
