package dev.syncbridge.salesforce.port;

import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.GovernorState;
import dev.syncbridge.salesforce.domain.Lane;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** ENT-09 access; every time is database time. */
public interface ApiBudgetRepository {

    /** The GLOBAL row as read (or locked). */
    record Global(GovernorState state, @Nullable Instant pausedUntil, boolean pauseExpired, int sharePercent,
                  @Nullable Integer observedUsed, @Nullable Integer observedMax) {
    }

    /** Why an acquisition was refused. */
    record Refusal(GovernorState state, boolean pauseExpired, double tokens, double refillPerSecond) {
    }

    /** TX-10: one conditional {@code UPDATE … RETURNING}; the GLOBAL state at that moment, or empty when refused. */
    Optional<GovernorState> acquire(Lane lane, int cost, boolean probe);

    Refusal refusal(Lane lane);

    /** Each lane's tokens, refilled to database time; no row is changed. */
    Map<Lane, Double> tokens();

    Global global();

    Global lockGlobal();

    void observed(ApiUsage usage, GovernorState state);

    /** Brings each lane's tokens up to now at the old rate, then sets the new rate. */
    void refill(Map<Lane, Double> perSecond);

    /** {@code LIMIT_PAUSED} until now + {@code pause}; returns the end. */
    Instant pause(Duration pause);

    /** Ends an expired pause; false when there was none to end (another call already did). */
    boolean endExpiredPause(GovernorState next);
}
