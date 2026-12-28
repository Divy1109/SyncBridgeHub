package dev.syncbridge.sync.adapter.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code integrationUserId} is the Salesforce user the hub writes as (echo suppression, FR-05);
 * {@code standardPricebookId} and {@code multiCurrency} describe the org for PricebookEntry writes (docs/12 §2.4).
 */
@ConfigurationProperties("syncbridge.sync")
public record SyncProperties(@Nullable String integrationUserId, @Nullable String standardPricebookId,
                             boolean multiCurrency) {

    /**
     * The value OpenTofu gives a new SSM parameter until the operator sets it (ADR-0017); the ops module has the
     * same constant, but sync may not depend on ops (ADR-0018).
     */
    static final String SSM_PLACEHOLDER = "placeholder-set-with-aws-cli";

    public SyncProperties {
        standardPricebookId = unsetIfPlaceholder(standardPricebookId); // FC-41: never send the placeholder as an ID
        integrationUserId = unsetIfPlaceholder(integrationUserId);
    }

    private static @Nullable String unsetIfPlaceholder(@Nullable String value) {
        return value == null || SSM_PLACEHOLDER.equals(value.trim()) ? null : value;
    }
}
