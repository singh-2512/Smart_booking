package com.smartbooking.security;

import com.smartbooking.users.User;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * Issues access tokens (AUTH-03). Tokens are self-contained and verified without a
 * database lookup, which is why they are short-lived: an issued access token cannot be
 * revoked before it expires. Revocable, long-lived sessions are the refresh tokens (AUTH-T002).
 */
public class JwtTokenService {

    /** Claim carrying role names; mapped to {@code ROLE_*} authorities by {@link SecurityConfig}. */
    public static final String ROLES_CLAIM = "roles";

    /** Claim naming the refresh-token family (sign-in session) the access token was issued for. */
    public static final String SESSION_CLAIM = "sid";

    private final JwtEncoder encoder;
    private final JwtProperties properties;
    private final String keyId;
    private final Clock clock;

    public JwtTokenService(JwtEncoder encoder, JwtProperties properties, String keyId, Clock clock) {
        this.encoder = encoder;
        this.properties = properties;
        this.keyId = keyId;
        this.clock = clock;
    }

    public IssuedToken issueAccessToken(User user) {
        return issueAccessToken(user, null);
    }

    /** {@code sessionId} lets "my sessions" mark the current one and keep it on password change. */
    public IssuedToken issueAccessToken(User user, UUID sessionId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.accessTokenTtl());
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(properties.audience()))
                .subject(user.getId().toString())
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(expiresAt)
                .claim(ROLES_CLAIM, List.of(user.getRole().name()));
        if (sessionId != null) {
            builder.claim(SESSION_CLAIM, sessionId.toString());
        }
        JwtClaimsSet claims = builder.build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, expiresAt, properties.accessTokenTtl().toSeconds());
    }

    public record IssuedToken(String value, Instant expiresAt, long expiresInSeconds) {
    }
}
