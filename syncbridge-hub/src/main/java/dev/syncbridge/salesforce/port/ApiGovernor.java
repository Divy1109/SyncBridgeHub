package dev.syncbridge.salesforce.port;

import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.Lane;
import java.util.Set;

/**
 * Every Salesforce call takes tokens here first (ADR-0011, TX-10) and reports what Salesforce answered: the usage in
 * {@code Sforce-Limit-Info}, a success, or {@code REQUEST_LIMIT_EXCEEDED}.
 */
public interface ApiGovernor {

    /** Takes {@code cost} tokens from {@code lane}; throws {@code GOVERNOR_NO_TOKEN} when the lane may not call. */
    void acquire(Lane lane, int cost);

    /** One LIVE token for a usage probe ({@code /limits}); refused only while {@code LIMIT_PAUSED} runs. */
    void acquireProbe();

    void observe(ApiUsage usage);

    /** A 2xx answer; ends an expired {@code LIMIT_PAUSED}. */
    void succeeded();

    /** {@code 403 REQUEST_LIMIT_EXCEEDED}: every lane pauses for the limit pause and the alarm fires. */
    void limitExceeded(String detail);

    /**
     * Lanes that may call now: the state allows them and they hold at least one token. The writer claims only these,
     * so writes wait in the queue while a lane is empty and the next token carries them in one batch (FC-37).
     */
    Set<Lane> openLanes();
}
