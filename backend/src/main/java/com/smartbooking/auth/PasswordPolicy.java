package com.smartbooking.auth;

import com.smartbooking.config.ApiProcess;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Password rules for new passwords (AUTH-05), following NIST SP 800-63B: length over
 * composition rules, plus a blocklist. Returns every violated rule so the client can
 * show all of them at once.
 */
@ApiProcess
@Component
public class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    /** BCrypt only reads the first 72 bytes; longer input would be silently truncated. */
    public static final int MAX_BCRYPT_BYTES = 72;

    /**
     * Common passwords that satisfy the length rule. Shorter common passwords are already
     * rejected by length. A breached-password service (k-anonymity lookup) would catch far
     * more; this list covers the obvious cases without a network dependency.
     */
    private static final Set<String> BLOCKLIST = Set.of(
            "password1234", "password12345", "password123456", "passwordpassword",
            "123456789012", "1234567890123", "12345678901234", "111111111111",
            "000000000000", "qwertyuiopas", "qwertyuiop123", "qwerty123456",
            "1q2w3e4r5t6y", "1qaz2wsx3edc", "zaq12wsxcde3", "iloveyou1234",
            "letmein12345", "welcome12345", "administrator", "changeme1234",
            "abc123456789", "abcdefghijkl", "monkey123456", "football1234",
            "baseball1234", "superman1234", "trustno1trustno1", "smartbooking",
            "smartbooking1", "smartbooking123");

    public List<String> violations(String password, String email) {
        List<String> problems = new ArrayList<>();
        if (password == null || password.isEmpty()) {
            problems.add("Password is required.");
            return problems;
        }
        int length = password.codePointCount(0, password.length());
        if (length < MIN_LENGTH) {
            problems.add("Password must be at least " + MIN_LENGTH + " characters.");
        }
        if (length > MAX_LENGTH) {
            problems.add("Password must be at most " + MAX_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BCRYPT_BYTES) {
            problems.add("Password must be at most " + MAX_BCRYPT_BYTES + " bytes when UTF-8 encoded.");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (BLOCKLIST.contains(lower)) {
            problems.add("Password is too common.");
        }
        if (password.codePoints().distinct().count() == 1) {
            problems.add("Password must not repeat a single character.");
        }
        String localPart = emailLocalPart(email);
        if (localPart.length() >= 3 && lower.contains(localPart)) {
            problems.add("Password must not contain your email address.");
        }
        return problems;
    }

    private static String emailLocalPart(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        return (at > 0 ? email.substring(0, at) : email).strip().toLowerCase(Locale.ROOT);
    }
}
