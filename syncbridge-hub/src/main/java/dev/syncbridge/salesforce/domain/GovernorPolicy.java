package dev.syncbridge.salesforce.domain;

import java.util.EnumMap;
import java.util.Map;

/**
 * The pure arithmetic of ADR-0011 and the state machine of docs/13 §4.4. Remaining share is the part of SyncBridge's
 * share of the org's daily maximum that the org has not used yet ({@code share × max − used}); the refill spreads it
 * over a rolling 24-hour horizon, split LIVE 60%, REPAIR 25%, BACKFILL 15%.
 */
public record GovernorPolicy(int liveOnlyBelowPercent, int pauseBelowPercent, int resumeAbovePercent) {

    public static final double HORIZON_SECONDS = 86_400;
    private static final Map<Lane, Double> SPLIT = new EnumMap<>(Map.of(Lane.LIVE, 0.60, Lane.REPAIR, 0.25,
            Lane.BACKFILL, 0.15));

    public GovernorPolicy {
        if (!(0 <= pauseBelowPercent && pauseBelowPercent < liveOnlyBelowPercent
                && liveOnlyBelowPercent <= resumeAbovePercent && resumeAbovePercent <= 100)) {
            throw new IllegalArgumentException("need 0 ≤ pause < live-only ≤ resume ≤ 100");
        }
    }

    /** Calls in SyncBridge's share of the daily maximum. */
    public static double shareCalls(int sharePercent, ApiUsage usage) {
        return Math.max(0, usage.max()) * sharePercent / 100.0;
    }

    /** Percentage of the share still unused, 0–100; 0 when the maximum is unknown. */
    public static double remainingPercent(int sharePercent, ApiUsage usage) {
        double share = shareCalls(sharePercent, usage);
        if (share <= 0) {
            return 0;
        }
        return Math.clamp((share - usage.used()) / share * 100, 0, 100);
    }

    /** Total refill per second, ≥ 0: what is left of the share spread over the horizon. */
    public static double totalRefill(int sharePercent, ApiUsage usage) {
        return Math.max(0, shareCalls(sharePercent, usage) - usage.used()) / HORIZON_SECONDS;
    }

    public static Map<Lane, Double> laneRefill(double total) {
        Map<Lane, Double> out = new EnumMap<>(Lane.class);
        SPLIT.forEach((lane, part) -> out.put(lane, Math.max(0, total) * part));
        return out;
    }

    /** Token bucket refill: never above capacity, never below what was there. */
    public static double refill(double tokens, double capacity, double perSecond, double elapsedSeconds) {
        return Math.min(capacity, Math.max(tokens, tokens + Math.max(0, elapsedSeconds) * Math.max(0, perSecond)));
    }

    /**
     * The next state after an observation of usage. {@code LIMIT_PAUSED} is left only by a successful probe call
     * ({@link #afterProbe}), never by an observation.
     */
    public GovernorState next(GovernorState current, double remainingPercent) {
        if (current == GovernorState.LIMIT_PAUSED) {
            return current;
        }
        if (remainingPercent < pauseBelowPercent) {
            return GovernorState.WRITES_PAUSED;
        }
        return switch (current) {
            case WRITES_PAUSED -> GovernorState.LIVE_ONLY;
            case LIVE_ONLY -> remainingPercent >= resumeAbovePercent ? GovernorState.NORMAL : GovernorState.LIVE_ONLY;
            default -> remainingPercent < liveOnlyBelowPercent ? GovernorState.LIVE_ONLY : GovernorState.NORMAL;
        };
    }

    /** After the pause, the first successful call lets LIVE run; the next observation may widen it. */
    public static GovernorState afterProbe() {
        return GovernorState.LIVE_ONLY;
    }
}
