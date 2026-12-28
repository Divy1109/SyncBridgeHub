package dev.syncbridge.salesforce.port;

import dev.syncbridge.salesforce.domain.SalesforceSession;

/**
 * Mints a new access token (ADR-0009 JWT bearer). Throws {@code SyncBridgeException} with {@code SF_AUTH} when a
 * retry may succeed (network, 5xx) and {@code SF_AUTH_CONFIG} when it cannot ({@code invalid_grant},
 * {@code invalid_client}, missing key).
 */
public interface TokenMinter {

    SalesforceSession mint();
}
