package dev.syncbridge.platform.api;

import dev.syncbridge.platform.domain.FlowId;
import java.util.List;

/**
 * Pause and resume of flows (WF-13, FR-33). {@link #isRunning} is cached for 2 s (ADR-0019) and is a hint for loops;
 * a paused flow is honoured by its loop within that time.
 */
public interface FlowControl {

    boolean isRunning(FlowId flow);

    List<FlowState> all();

    FlowState get(FlowId flow);

    /**
     * Changes a flow's state with an optimistic version check and writes one audit event in the same transaction.
     * Pausing requires a reason. Throws {@code OptimisticConflictException} when {@code expectedVersion} is stale.
     */
    FlowState change(FlowId flow, boolean running, String reason, AuditActor actor, long expectedVersion);
}
