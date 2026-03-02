package com.smartbooking.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartbooking.users.Role;
import com.smartbooking.users.User;
import java.lang.reflect.Field;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Token issuing and verification without a Spring context. */
class JwtTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-26T12:00:00Z");
    private final JwtConfig config = new JwtConfig();

    @Test
    void issuedTokenCarriesIdentityRolesAudienceAndKeyId() throws Exception {
        JwtProperties props = properties("key-a", pem(newKeyPair(), true), List.of());
        Fixture fixture = fixture(props, Clock.fixed(NOW, ZoneOffset.UTC));
        User user = user(Role.ADMIN);

        JwtTokenService.IssuedToken token = fixture.tokens.issueAccessToken(user);
        Jwt jwt = fixture.decoder.decode(token.value());

        assertThat(jwt.getSubject()).isEqualTo(user.getId().toString());
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat(jwt.getAudience()).containsExactly("smart-booking-api");
        assertThat(jwt.getHeaders()).containsEntry("kid", "key-a").containsEntry("alg", "RS256");
        assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(token.expiresInSeconds()).isEqualTo(900);
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        JwtProperties props = properties("key-a", pem(newKeyPair(), true), List.of());
        JwtKeys keys = JwtKeys.from(props);
        String token = new JwtTokenService(config.jwtEncoder(keys), props, "key-a", Clock.fixed(NOW, ZoneOffset.UTC))
                .issueAccessToken(user(Role.CUSTOMER)).value();
        JwtDecoder laterDecoder = config.jwtDecoder(keys, props, Clock.fixed(NOW.plus(Duration.ofMinutes(16)), ZoneOffset.UTC));

        assertThatThrownBy(() -> laterDecoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenForAnotherAudienceIsRejected() throws Exception {
        String privatePem = pem(newKeyPair(), true);
        JwtProperties issuing = new JwtProperties("smart-booking", "some-other-api", Duration.ofMinutes(15), "key-a",
                privatePem, false, List.of());
        JwtProperties verifying = properties("key-a", privatePem, List.of());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        String token = fixture(issuing, clock).tokens.issueAccessToken(user(Role.CUSTOMER)).value();

        JwtDecoder decoder = config.jwtDecoder(JwtKeys.from(verifying), verifying, clock);
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenSignedWithUnknownKeyIsRejected() throws Exception {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        String token = fixture(properties("key-a", pem(newKeyPair(), true), List.of()), clock)
                .tokens.issueAccessToken(user(Role.CUSTOMER)).value();
        Fixture other = fixture(properties("key-a", pem(newKeyPair(), true), List.of()), clock);

        assertThatThrownBy(() -> other.decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void rotationKeepsTokensFromRetiredKeyValidWhileItIsListed() throws Exception {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        KeyPair oldPair = newKeyPair();
        String oldToken = fixture(properties("key-old", pem(oldPair, true), List.of()), clock)
                .tokens.issueAccessToken(user(Role.CUSTOMER)).value();

        JwtProperties rotated = properties("key-new", pem(newKeyPair(), true),
                List.of(new JwtProperties.VerificationKey("key-old", pem(oldPair, false))));
        Fixture afterRotation = fixture(rotated, clock);

        assertThat(afterRotation.decoder.decode(oldToken).getHeaders()).containsEntry("kid", "key-old");
        String newToken = afterRotation.tokens.issueAccessToken(user(Role.CUSTOMER)).value();
        assertThat(afterRotation.decoder.decode(newToken).getHeaders()).containsEntry("kid", "key-new");
    }

    @Test
    void missingKeyOutsideLocalProfilesFailsWithActionableMessage() {
        JwtProperties props = new JwtProperties("smart-booking", "smart-booking-api", Duration.ofMinutes(15), "key-a",
                "", false, List.of());

        assertThatThrownBy(() -> JwtKeys.from(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SIGNING_KEY");
    }

    @Test
    void malformedKeyErrorDoesNotEchoKeyMaterial() {
        String bogus = "-----BEGIN PRIVATE KEY-----\nTk9UQUtFWQ==\n-----END PRIVATE KEY-----";
        JwtProperties props = properties("key-a", bogus, List.of());

        assertThatThrownBy(() -> JwtKeys.from(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("Tk9UQUtFWQ");
    }

    private record Fixture(JwtTokenService tokens, JwtDecoder decoder) {
    }

    private Fixture fixture(JwtProperties props, Clock clock) {
        JwtKeys keys = JwtKeys.from(props);
        return new Fixture(new JwtTokenService(config.jwtEncoder(keys), props, keys.signingKey().getKeyID(), clock),
                config.jwtDecoder(keys, props, clock));
    }

    private static JwtProperties properties(String keyId, String privatePem, List<JwtProperties.VerificationKey> previous) {
        return new JwtProperties("smart-booking", "smart-booking-api", Duration.ofMinutes(15), keyId, privatePem,
                false, previous);
    }

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String pem(KeyPair pair, boolean privateKey) {
        String type = privateKey ? "PRIVATE KEY" : "PUBLIC KEY";
        byte[] der = privateKey ? pair.getPrivate().getEncoded() : pair.getPublic().getEncoded();
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + type + "-----";
    }

    /** A user with an id, as if loaded from the database. */
    private static User user(Role role) throws Exception {
        User user = new User("ana@example.test", "Ana", "{noop}x", role);
        Field id = User.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(user, UUID.randomUUID());
        return user;
    }
}
