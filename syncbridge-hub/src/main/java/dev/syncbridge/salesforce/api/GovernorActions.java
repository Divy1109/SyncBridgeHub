package dev.syncbridge.salesforce.api;

import dev.syncbridge.platform.api.AuditActor;

/** API-35: SyncBridge's share of the org's daily API calls; joins the caller's transaction. */
public interface GovernorActions {

    /**
     * Sets the GLOBAL row's {@code share_percent} (1–90) when its version matches; refill rates follow at the next
     * refresh (within 60 s). Audit {@code GOVERNOR_SHARE_CHANGED}.
     */
    void changeShare(int sharePercent, String reason, long expectedVersion, AuditActor actor);
}
