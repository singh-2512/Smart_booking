package com.smartbooking.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Access-token settings under {@code app.security.jwt} (AUTH-03, AUTH-13).
 *
 * @param issuer value of the {@code iss} claim; validated on every request
 * @param audience required entry of the {@code aud} claim
 * @param accessTokenTtl lifetime of an access token; short because access tokens are not revocable
 * @param keyId {@code kid} header written into tokens signed with the active key
 * @param signingKey PKCS#8 PEM RSA private key (from Secrets Manager in AWS); blank only with an ephemeral key
 * @param allowEphemeralKey local/test only: generate a throwaway key when none is configured
 * @param previousKeys public keys of retired signing keys, still accepted for verification during rotation
 */
@Validated
@ConfigurationProperties(prefix = "app.security.jwt")
public record JwtProperties(
        @NotBlank String issuer,
        @NotBlank String audience,
        @NotNull Duration accessTokenTtl,
        @NotBlank String keyId,
        String signingKey,
        boolean allowEphemeralKey,
        List<@Valid VerificationKey> previousKeys) {

    public JwtProperties {
        previousKeys = previousKeys == null ? List.of() : List.copyOf(previousKeys);
    }

    /** A retired key: its {@code kid} and X.509 (SubjectPublicKeyInfo) PEM public key. */
    public record VerificationKey(@NotBlank String keyId, @NotBlank String publicKey) {
    }
}
