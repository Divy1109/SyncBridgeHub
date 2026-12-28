package dev.syncbridge.platform.application;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.platform.port.FlowControlRepository;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * WF-13: flow states, cached 2 s for loops (ADR-0019); changes are version-checked and audited (TX-09).
 *
 * <p>The cache loads asynchronously on its own virtual thread. A synchronous Caffeine load runs inside the map's
 * bin monitor; on Java 21 every loop waiting on that monitor pins its carrier thread, and during a database outage
 * the pinned loops starved the virtual threads that Hikari's connection hand-off needed (TS-114). Waiting on the
 * future unmounts the caller instead.
 */
@Service
class FlowControlService implements FlowControl {

    private final FlowControlRepository flows;
    private final AuditLog audit;
    private final AsyncLoadingCache<FlowId, Boolean> running;

    FlowControlService(FlowControlRepository flows, AuditLog audit) {
        this.flows = flows;
        this.audit = audit;
        this.running = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(2)).maximumSize(20)
                .executor(task -> Thread.ofVirtual().name("flow-state-load").start(task))
                .buildAsync(id -> flows.find(id).map(FlowState::running).orElse(true));
    }

    @Override
    public boolean isRunning(FlowId flow) {
        try {
            return running.get(flow).join();
        } catch (CompletionException e) {
            // a failed load is not cached; give the caller the original failure, e.g. a connection error
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<FlowState> all() {
        return flows.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public FlowState get(FlowId flow) {
        return flows.find(flow).orElseThrow(() -> ApiProblemException.notFound("Flow " + flow.id()));
    }

    @Override
    @Transactional
    public FlowState change(FlowId flow, boolean run, String reason, AuditActor actor, long expectedVersion) {
        if (!run && reason.isBlank()) {
            throw new IllegalArgumentException("A paused flow needs a reason");
        }
        FlowState before = get(flow);
        FlowState after = flows.update(flow, run, run ? null : reason, actor.id() == null ? actor.type() : actor.id(),
                expectedVersion).orElseThrow(() -> new OptimisticConflictException("flow " + flow.id()));
        audit.append(new AuditEntry(actor, run ? "FLOW_RESUMED" : "FLOW_PAUSED", "flow", flow.id(), reason,
                "{\"state\":\"" + (before.running() ? "RUNNING" : "PAUSED") + "\"}",
                "{\"state\":\"" + (after.running() ? "RUNNING" : "PAUSED") + "\"}", "SUCCEEDED", null,
                CorrelationContext.current().orElse(null)));
        running.synchronous().invalidate(flow);
        return after;
    }
}
