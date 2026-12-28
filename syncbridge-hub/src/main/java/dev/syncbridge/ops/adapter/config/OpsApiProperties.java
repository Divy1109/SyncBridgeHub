package dev.syncbridge.ops.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.ops-api.*} (docs/19 §4.2, ADR-0010, docs/14 §3).
 *
 * @param expectedIssuer the Salesforce org ID the tokens carry in {@code iss}; empty means no token is accepted
 * @param signingCertPem the org's current signing certificate (or public key), PEM
 * @param signingCertPemNext the next certificate during a rotation, PEM; may be empty
 * @param localPublicKeyPem the developer's test key, accepted only with profile {@code local-auth}
 *
 * <p>The issuer and the two certificates come from SSM in AWS (ADR-0017). Until the owner puts the real values (docs/19 §5
 * step 13, after the first rollout) they hold the placeholder the {@code ssm} Terraform module writes; that value
 * counts as not set, so the hub starts and refuses every {@code /api/v1} request (FC-39). Any other value that is
 * not a valid PEM still stops startup.
 */
@ConfigurationProperties("syncbridge.ops-api")
public record OpsApiProperties(
        @DefaultValue("") String expectedIssuer,
        @DefaultValue("syncbridge-ops-api") String audience,
        @DefaultValue("") String signingCertPem,
        @DefaultValue("") String signingCertPemNext,
        @DefaultValue("") String localPublicKeyPem,
        @DefaultValue("30s") Duration clockSkew,
        @DefaultValue("5m") Duration maxTokenAge,
        @DefaultValue("60") int readsPerMinute,
        @DefaultValue("20") int mutationsPerMinute,
        @DefaultValue("65536") long maxBodyBytes,
        @DefaultValue("5s") Duration statusCache) {

    /** The value {@code infra/terraform/modules/ssm} writes into every parameter before the owner sets it. */
    public static final String SSM_PLACEHOLDER = "placeholder-set-with-aws-cli";

    public OpsApiProperties {
        expectedIssuer = unsetIfPlaceholder(expectedIssuer);
        signingCertPem = unsetIfPlaceholder(signingCertPem);
        signingCertPemNext = unsetIfPlaceholder(signingCertPemNext);
    }

    /** FC-39: an SSM value still holding the Terraform placeholder counts as not set. */
    public static String unsetIfPlaceholder(String value) {
        return value == null || SSM_PLACEHOLDER.equals(value.trim()) ? "" : value;
    }
}
