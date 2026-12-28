package dev.syncbridge.ops.adapter.security;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/** Reads an RSA verification key from a PEM certificate (Salesforce) or a PEM public key (local test key). */
final class PemKeys {

    private PemKeys() {
    }

    static RSAPublicKey rsaPublicKey(String pem) {
        try {
            String text = pem.trim().replace("\\n", "\n");
            if (text.contains("BEGIN CERTIFICATE")) {
                var cert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)));
                return (RSAPublicKey) cert.getPublicKey();
            }
            if (text.contains("BEGIN PUBLIC KEY")) {
                String base64 = text.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
                return (RSAPublicKey) KeyFactory.getInstance("RSA")
                        .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
            }
        } catch (GeneralSecurityException | ClassCastException | IllegalArgumentException e) {
            throw new IllegalStateException("ops-api verification key is not a valid RSA certificate or public key", e);
        }
        throw new IllegalStateException("ops-api verification key must be a PEM certificate or public key");
    }

    /** The certificate's end of validity; empty for a bare public key (ALR-15 then has nothing to watch). */
    static Optional<Instant> notAfter(String pem) {
        String text = pem.trim().replace("\\n", "\n");
        if (!text.contains("BEGIN CERTIFICATE")) {
            return Optional.empty();
        }
        try {
            var cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)));
            return Optional.of(cert.getNotAfter().toInstant());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("ops-api signing certificate is not a valid X.509 certificate", e);
        }
    }
}
