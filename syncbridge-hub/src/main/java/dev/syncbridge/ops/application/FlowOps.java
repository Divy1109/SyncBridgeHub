package dev.syncbridge.ops.application;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** API-19 and API-20 (FR-33, WF-13): flow states and pause/resume. */
@Service
public class FlowOps {

    /** docs/06 §5: what pausing each flow does. */
    private static final Map<FlowId, String> EFFECT = Map.of(
            FlowId.INBOX_PROCESSING, "Events keep arriving and are checkpointed; nothing is applied",
            FlowId.ORDER_SAGA, "New sagas wait in STARTED; running sagas hold at their next step",
            FlowId.ERP_DISPATCH, "Commands accumulate in SQS (14-day retention)",
            FlowId.ERP_EVENT_INTAKE, "Events accumulate in SQS",
            FlowId.SF_WRITE, "Write requests accumulate and coalesce",
            FlowId.RECONCILIATION_REPAIR, "Diffs recorded, not repaired",
            FlowId.BACKFILL, "Backfill runs wait");

    /** One flow as API-19/20 show it. */
    public record FlowView(String flowId, String state, @Nullable String reason, String changedBy, Instant changedAt,
                           long version, String effect) {
    }

    private final FlowControl flows;
    private final AuditLog audit;

    public FlowOps(FlowControl flows, AuditLog audit) {
        this.flows = flows;
        this.audit = audit;
    }

    public List<FlowView> all() {
        return flows.all().stream().map(FlowOps::view).toList();
    }

    /** Pauses or resumes; the current state again is a no-op audited {@code NO_CHANGE}. Runs inside TX-09. */
    public FlowView change(Caller caller, String flowId, boolean run, String reason, long expectedVersion) {
        FlowId flow = flow(flowId);
        FlowState current = flows.get(flow);
        if (current.running() == run) {
            audit.append(new AuditEntry(caller.auditActor(), "NO_CHANGE", "flow", flow.id(), reason, null, null,
                    "SUCCEEDED", null, CorrelationContext.current().orElse(null)));
            return view(current);
        }
        try {
            return view(flows.change(flow, run, reason, caller.auditActor(), expectedVersion));
        } catch (OptimisticConflictException e) {
            throw ApiProblemException.conflictChanged("Flow " + flow.id() + " changed; reload and try again",
                    flows.get(flow).version());
        }
    }

    public static FlowId flow(String flowId) {
        try {
            return FlowId.fromId(flowId);
        } catch (IllegalArgumentException e) {
            throw ApiProblemException.notFound("Flow " + flowId);
        }
    }

    private static FlowView view(FlowState s) {
        return new FlowView(s.flow().id(), s.running() ? "RUNNING" : "PAUSED", s.reason(), s.changedBy(), s.changedAt(),
                s.version(), EFFECT.get(s.flow()));
    }
}
