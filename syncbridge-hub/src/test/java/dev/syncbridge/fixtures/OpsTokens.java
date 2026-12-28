package dev.syncbridge.fixtures;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.function.UnaryOperator;

/**
 * Ops-api tokens for tests (ADR-0010 claims). The RSA key pairs are generated in memory when the test JVM starts;
 * no key is ever written to the repository.
 */
public final class OpsTokens {

    public static final String ORG_ID = "00DJ0000000NwTrMAK";
    public static final String AUDIENCE = "syncbridge-ops-api";
    public static final KeyPair CURRENT = generate();
    public static final KeyPair NEXT = generate();
    public static final KeyPair STRANGER = generate();

    private OpsTokens() {
    }

    /** PEM of a public key, as SSM would hold the certificate's key. */
    public static String publicPem(KeyPair kp) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(kp.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    /** Valid claims for {@code sub} at {@code now}: issued now, valid 2 minutes. */
    public static JWTClaimsSet.Builder claims(String sub, Instant now) {
        return new JWTClaimsSet.Builder().issuer(ORG_ID).audience(AUDIENCE).subject(sub)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(120)));
    }

    public static String token(String sub, Instant now) {
        return signed(CURRENT, claims(sub, now).build());
    }

    public static String token(String sub, Instant now, UnaryOperator<JWTClaimsSet.Builder> change) {
        return signed(CURRENT, change.apply(claims(sub, now)).build());
    }

    public static String signed(KeyPair kp, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(kp.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** HS256 with a shared secret: must be refused (RS256 only, docs/14 §3). */
    public static String hs256(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(new byte[32]));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code alg: none}: must be refused. */
    public static String unsigned(JWTClaimsSet claims) {
        return new PlainJWT(claims).serialize();
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
