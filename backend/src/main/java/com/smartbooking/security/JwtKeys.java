package com.smartbooking.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Key material for access tokens. Holds the active signing key and the public keys that
 * are accepted for verification (active plus retired ones), each identified by its
 * {@code kid}. Rotation: deploy a new active key, move the old public key to
 * {@code previous-keys}, remove it once every token it signed has expired.
 */
public final class JwtKeys {

    private static final Logger log = LoggerFactory.getLogger(JwtKeys.class);

    private final RSAKey signingKey;
    private final JWKSet verificationKeys;

    private JwtKeys(RSAKey signingKey, List<RSAKey> retired) {
        this.signingKey = signingKey;
        List<com.nimbusds.jose.jwk.JWK> all = new ArrayList<>();
        all.add(signingKey.toPublicJWK());
        retired.forEach(all::add);
        this.verificationKeys = new JWKSet(all);
    }

    public static JwtKeys from(JwtProperties properties) {
        RSAKey active = properties.signingKey() == null || properties.signingKey().isBlank()
                ? ephemeral(properties)
                : configured(properties.keyId(), properties.signingKey());
        List<RSAKey> retired = properties.previousKeys().stream()
                .map(key -> publicKey(key.keyId(), key.publicKey()))
                .toList();
        long duplicates = retired.stream().filter(k -> k.getKeyID().equals(active.getKeyID())).count();
        if (duplicates > 0) {
            throw new IllegalStateException("app.security.jwt.previous-keys reuses the active key id '"
                    + active.getKeyID() + "'; every key needs a distinct kid");
        }
        return new JwtKeys(active, retired);
    }

    /** Private signing key with its kid, for the encoder. */
    public RSAKey signingKey() {
        return signingKey;
    }

    /** Public keys selectable by kid, for the decoder. */
    public JWKSet verificationKeys() {
        return verificationKeys;
    }

    private static RSAKey ephemeral(JwtProperties properties) {
        if (!properties.allowEphemeralKey()) {
            throw new IllegalStateException("app.security.jwt.signing-key is not set. Provide a PKCS#8 PEM RSA private "
                    + "key through JWT_SIGNING_KEY (ephemeral keys are only allowed in the local and test profiles).");
        }
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            log.warn("Using an ephemeral JWT signing key: tokens become invalid when this process restarts "
                    + "and are not accepted by other instances. Never use this outside local development and tests.");
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey(pair.getPrivate())
                    .keyID(properties.keyId())
                    .keyUse(KeyUse.SIGNATURE)
                    .build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not generate an ephemeral RSA key", e);
        }
    }

    private static RSAKey configured(String keyId, String pem) {
        try {
            byte[] der = decodePem(pem, "PRIVATE KEY");
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) factory.generatePrivate(new PKCS8EncodedKeySpec(der));
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            if (publicKey.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("app.security.jwt.signing-key must be at least 2048 bits");
            }
            return new RSAKey.Builder(publicKey).privateKey(privateKey).keyID(keyId).keyUse(KeyUse.SIGNATURE).build();
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException e) {
            // The message deliberately omits the key material.
            throw new IllegalStateException("app.security.jwt.signing-key is not a valid PKCS#8 PEM RSA private key", e);
        }
    }

    private static RSAKey publicKey(String keyId, String pem) {
        try {
            byte[] der = decodePem(pem, "PUBLIC KEY");
            RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            return new RSAKey.Builder(key).keyID(keyId).keyUse(KeyUse.SIGNATURE).build();
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException e) {
            throw new IllegalStateException("app.security.jwt.previous-keys[" + keyId
                    + "] is not a valid X.509 PEM RSA public key", e);
        }
    }

    private static byte[] decodePem(String pem, String type) {
        String body = pem
                .replace("-----BEGIN " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }
}
