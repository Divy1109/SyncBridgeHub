package dev.syncbridge.salesforce.adapter.config;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.salesforce.*} (docs/19 §4.2). The consumer key, username and private key come from SSM in AWS
 * (ADR-0017) and are absent locally; a missing value fails the first mint with {@code SF_AUTH_CONFIG}, never startup.
 *
 * @param audience JWT {@code aud}; defaults to the login URL (ADR-0009 §3)
 * @param pubSubTarget gRPC target of the Pub/Sub API (TLS)
 */
@ConfigurationProperties("syncbridge.salesforce")
public record SalesforceProperties(
        @DefaultValue("https://login.salesforce.com") String loginUrl,
        @Nullable String audience,
        @DefaultValue("v66.0") String apiVersion,
        @Nullable String clientId,
        @Nullable String username,
        @Nullable String privateKeyPem,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        @DefaultValue("60m") Duration tokenMaxAge,
        @DefaultValue({"1s", "5s", "30s"}) List<Duration> tokenRetryDelays,
        @DefaultValue("api.pubsub.salesforce.com:7443") String pubSubTarget) {

    @Override
    public String audience() {
        return audience == null || audience.isBlank() ? loginUrl : audience;
    }

    @Override
    public String toString() {
        return "SalesforceProperties[loginUrl=" + loginUrl + ", apiVersion=" + apiVersion + ", clientId="
                + (clientId == null ? "unset" : "set") + ", username=" + (username == null ? "unset" : "set")
                + ", privateKeyPem=" + (privateKeyPem == null ? "unset" : "•••") + "]";
    }
}
