package com.smartbooking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordPolicyTest {

    private final PasswordPolicy policy = new PasswordPolicy();

    @Test
    void acceptsLongUncommonPassword() {
        assertThat(policy.violations("correct horse battery staple", "ana@example.test")).isEmpty();
    }

    @Test
    void rejectsShortPassword() {
        assertThat(policy.violations("short1!", "ana@example.test"))
                .containsExactly("Password must be at least 12 characters.");
    }

    @Test
    void rejectsCommonPasswordCaseInsensitively() {
        assertThat(policy.violations("Password1234", "ana@example.test")).contains("Password is too common.");
    }

    @Test
    void rejectsSingleRepeatedCharacter() {
        assertThat(policy.violations("aaaaaaaaaaaaaaa", "ana@example.test"))
                .contains("Password must not repeat a single character.");
    }

    @Test
    void rejectsPasswordContainingEmailLocalPart() {
        assertThat(policy.violations("my-anastasia-secret", "Anastasia@example.test"))
                .contains("Password must not contain your email address.");
    }

    @Test
    void countsCharactersNotUtf16UnitsForLength() {
        // 12 emoji = 12 code points (24 UTF-16 units, 48 UTF-8 bytes): long enough, within 72 bytes.
        assertThat(policy.violations("🔒".repeat(6) + "🌍".repeat(6), "ana@example.test")).isEmpty();
    }

    @Test
    void rejectsInputThatBcryptWouldTruncate() {
        // 20 four-byte characters = 80 UTF-8 bytes, below the 128-character limit.
        assertThat(policy.violations("🔒".repeat(10) + "🌍".repeat(10), "ana@example.test"))
                .containsExactly("Password must be at most 72 bytes when UTF-8 encoded.");
    }

    @Test
    void reportsEveryViolationAtOnce() {
        assertThat(policy.violations("ana", "ana@example.test")).hasSize(2);
    }
}
