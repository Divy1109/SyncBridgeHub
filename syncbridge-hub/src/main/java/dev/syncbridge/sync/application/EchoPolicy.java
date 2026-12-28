package dev.syncbridge.sync.application;

import org.jspecify.annotations.Nullable;

/**
 * Who could have caused a change (FR-05, docs/12 §2.3): the hub's integration user or a request tagged
 * {@code client=SyncBridge}. Being a candidate is never enough on its own; the values must also equal what the hub
 * last wrote.
 */
public record EchoPolicy(@Nullable String integrationUserId) {

    static final String CLIENT_TAG = "client=SyncBridge";

    public boolean isCandidate(@Nullable String commitUser, @Nullable String changeOrigin) {
        boolean byUser = integrationUserId != null && !integrationUserId.isBlank()
                && sameSalesforceId(integrationUserId, commitUser);
        boolean byClient = changeOrigin != null && changeOrigin.contains(CLIENT_TAG);
        return byUser || byClient;
    }

    /** Salesforce IDs compare on their case-sensitive 15-character prefix (15- and 18-character forms are equal). */
    static boolean sameSalesforceId(String a, @Nullable String b) {
        if (b == null || a.length() < 15 || b.length() < 15) {
            return a.equals(b);
        }
        return a.substring(0, 15).equals(b.substring(0, 15));
    }
}
