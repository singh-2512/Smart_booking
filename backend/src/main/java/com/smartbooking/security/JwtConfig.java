package com.smartbooking.security;

import com.smartbooking.auth.AuthProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.smartbooking.config.ApiProcess;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Token signing/verification and password hashing beans (API process only; the worker has no signing key). */
@ApiProcess
@Configuration
@EnableConfigurationProperties({JwtProperties.class, AuthProperties.class})
public class JwtConfig {

    /** Allowed difference between this server's clock and the token's iat/nbf/exp. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    @Bean
    JwtKeys jwtKeys(JwtProperties properties) {
        return JwtKeys.from(properties);
    }

    @Bean
    JwtEncoder jwtEncoder(JwtKeys keys) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(keys.signingKey())));
    }

    /**
     * Verifies RS256 signatures with the key named by the token's {@code kid}, then checks
     * issuer, audience and expiry. Algorithm is pinned: a token claiming {@code none} or
     * HS256 is rejected before any key is consulted.
     */
    @Bean
    JwtDecoder jwtDecoder(JwtKeys keys, JwtProperties properties, Clock clock) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(
                JWSAlgorithm.RS256, new ImmutableJWKSet<>(keys.verificationKeys())));
        // Claims are validated by Spring's validators below, with one clock and one skew.
        processor.setJWTClaimsSetVerifier((claims, context) -> { });

        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(properties.audience()));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps, new JwtIssuerValidator(properties.issuer()), audience));
        return decoder;
    }

    @Bean
    JwtTokenService jwtTokenService(JwtEncoder encoder, JwtProperties properties, JwtKeys keys, Clock clock) {
        return new JwtTokenService(encoder, properties, keys.signingKey().getKeyID(), clock);
    }

    /**
     * Delegating encoder: hashes are stored as {@code {bcrypt}...}, so the algorithm can
     * be upgraded later and old hashes still verify (AUTH-05).
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }
}
