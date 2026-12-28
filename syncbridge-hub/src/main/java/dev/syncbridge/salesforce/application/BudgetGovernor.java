package dev.syncbridge.salesforce.application;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.GovernorPolicy;
import dev.syncbridge.salesforce.domain.GovernorState;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.port.ApiBudgetRepository;
import dev.syncbridge.salesforce.port.ApiGovernor;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Postgres token-bucket governor of ADR-0011 (CMP-10). {@link #acquire} is TX-10 (one autocommit statement); a
 * refusal for want of tokens waits at most {@code acquireWait}, a refusal by state does not wait. Usage observations
 * recompute the state (docs/13 §4.4) and the lane refill rates. State changes are audited and logged at WARN.
 * Metrics: {@code syncbridge.sf.api.calls{lane}}, {@code syncbridge.governor.remaining.share.percent},
 * {@code syncbridge.governor.limit.paused}.
 */
public class BudgetGovernor implements ApiGovernor {

    public record Settings(GovernorPolicy policy, Duration limitPause, Duration acquireWait) {
    }

    private static final Logger log = LoggerFactory.getLogger(BudgetGovernor.class);
    private static final AuditActor ACTOR = AuditActor.system("governor");
    private final ApiBudgetRepository budget;
    private final AuditLog audit;
    private final MeterRegistry meters;
    private final Settings settings;
    /** The state the last acquisition saw: only spares {@link #succeeded} a no-op update; never decides a call. */
    private volatile GovernorState lastSeen = GovernorState.NORMAL;
    private final AtomicLong remainingPercent = new AtomicLong(100);
    private final AtomicInteger limitPaused = new AtomicInteger();

    public BudgetGovernor(ApiBudgetRepository budget, AuditLog audit, MeterRegistry meters, Settings settings) {
        this.budget = budget;
        this.audit = audit;
        this.meters = meters;
        this.settings = settings;
        meters.gauge("syncbridge.governor.remaining.share.percent", remainingPercent);
        meters.gauge("syncbridge.governor.limit.paused", limitPaused);
    }

    @Override
    public void acquire(Lane lane, int cost) {
        take(lane, cost, false);
    }

    @Override
    public void acquireProbe() {
        take(Lane.LIVE, 1, true);
    }

    private void take(Lane lane, int cost, boolean probe) {
        long deadline = System.nanoTime() + settings.acquireWait().toNanos();
        while (true) {
            Optional<GovernorState> state = budget.acquire(lane, cost, probe);
            if (state.isPresent()) {
                lastSeen = state.get();
                meters.counter("syncbridge.sf.api.calls", "lane", lane.name()).increment(cost);
                return;
            }
            ApiBudgetRepository.Refusal r = budget.refusal(lane);
            lastSeen = r.state();
            boolean stateAllows = probe ? !(r.state() == GovernorState.LIMIT_PAUSED && !r.pauseExpired())
                    : r.state().allows(lane, r.pauseExpired());
            if (!stateAllows) {
                throw new SyncBridgeException(ErrorCode.GOVERNOR_NO_TOKEN,
                        "governor is " + r.state() + "; lane " + lane + " may not call Salesforce");
            }
            long waitNanos = r.refillPerSecond() <= 0 ? Long.MAX_VALUE
                    : (long) Math.ceil((cost - r.tokens()) / r.refillPerSecond() * 1e9);
            if (waitNanos > deadline - System.nanoTime()) { // no overflow when the lane never refills
                throw new SyncBridgeException(ErrorCode.GOVERNOR_NO_TOKEN, "lane " + lane + " has "
                        + String.format("%.3f", r.tokens()) + " of " + cost + " token(s)");
            }
            LockSupport.parkNanos(Math.max(waitNanos, TimeUnit.MILLISECONDS.toNanos(10)));
        }
    }

    @Override
    @Transactional
    public void observe(ApiUsage usage) {
        ApiBudgetRepository.Global g = budget.lockGlobal();
        double remaining = GovernorPolicy.remainingPercent(g.sharePercent(), usage);
        GovernorState next = settings.policy().next(g.state(), remaining);
        budget.observed(usage, next);
        budget.refill(GovernorPolicy.laneRefill(GovernorPolicy.totalRefill(g.sharePercent(), usage)));
        remainingPercent.set(Math.round(remaining));
        if (next != g.state()) {
            changed(g.state(), next, "remaining share " + Math.round(remaining) + "% (" + usage.used() + "/"
                    + usage.max() + " used)");
        }
    }

    @Override
    @Transactional
    public void succeeded() {
        if (lastSeen != GovernorState.LIMIT_PAUSED) {
            return;
        }
        if (budget.endExpiredPause(GovernorPolicy.afterProbe())) {
            lastSeen = GovernorPolicy.afterProbe();
            limitPaused.set(0);
            changed(GovernorState.LIMIT_PAUSED, GovernorPolicy.afterProbe(), "probe call succeeded after the pause");
        }
    }

    @Override
    @Transactional
    public void limitExceeded(String detail) {
        GovernorState before = budget.lockGlobal().state();
        Instant until = budget.pause(settings.limitPause());
        lastSeen = GovernorState.LIMIT_PAUSED;
        limitPaused.set(1);
        log.error("governor state LIMIT_PAUSED until {}: Salesforce answered {}", until, detail);
        audit.append(new AuditEntry(ACTOR, "GOVERNOR_STATE_CHANGED", "api_budget", "GLOBAL", detail,
                "{\"state\":\"" + before + "\"}", "{\"state\":\"LIMIT_PAUSED\",\"pausedUntil\":\"" + until + "\"}",
                "SUCCEEDED", null, null));
    }

    @Override
    public Set<Lane> openLanes() {
        ApiBudgetRepository.Global g = budget.global();
        lastSeen = g.state();
        limitPaused.set(g.state() == GovernorState.LIMIT_PAUSED ? 1 : 0);
        Map<Lane, Double> tokens = budget.tokens();
        Set<Lane> open = EnumSet.noneOf(Lane.class);
        for (Lane lane : Lane.values()) {
            if (g.state().allows(lane, g.pauseExpired()) && tokens.getOrDefault(lane, 0.0) >= 1.0) {
                open.add(lane);
            }
        }
        return open;
    }

    private void changed(GovernorState from, GovernorState to, String why) {
        log.warn("governor state {} -> {}: {}", from, to, why);
        audit.append(new AuditEntry(ACTOR, "GOVERNOR_STATE_CHANGED", "api_budget", "GLOBAL", why,
                "{\"state\":\"" + from + "\"}", "{\"state\":\"" + to + "\"}", "SUCCEEDED", null, null));
    }
}
