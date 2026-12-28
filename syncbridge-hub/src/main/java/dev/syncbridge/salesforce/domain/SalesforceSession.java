package dev.syncbridge.salesforce.domain;

import java.time.Instant;

/**
 * One minted OAuth access token with where it is valid (WF-16, ADR-0009). The token never appears in logs:
 * {@link #toString()} masks it.
 */
public record SalesforceSession(String accessToken, String instanceUrl, String orgId, Instant mintedAt) {

    /** Org ID from the identity URL of the token response, e.g. {@code https://login.salesforce.com/id/00D…/005…}. */
    public static String orgIdFromIdentityUrl(String identityUrl) {
        String[] parts = identityUrl.split("/");
        return parts.length >= 2 ? parts[parts.length - 2] : "";
    }

    @Override
    public String toString() {
        return "SalesforceSession[instanceUrl=" + instanceUrl + ", orgId=" + orgId + ", mintedAt=" + mintedAt
                + ", accessToken=•••]";
    }
}
