package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.ops.application.Caller;
import dev.syncbridge.ops.application.FlowOps;
import dev.syncbridge.ops.application.OpsMutations;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** API-19 and API-20 (docs/11 §4). */
@RestController
@RequestMapping("/api/v1/flows")
class FlowController {

    /** API-20 body. */
    record StateChange(@NotNull @Pattern(regexp = "PAUSED|RUNNING") String state,
                       @NotNull @Size(min = 10, max = 500) String reason, @NotNull Long expectedVersion) {

        StateChange {
            reason = reason == null ? null : reason.trim();
        }
    }

    private final FlowOps flows;
    private final OpsMutations mutations;

    FlowController(FlowOps flows, OpsMutations mutations) {
        this.flows = flows;
        this.mutations = mutations;
    }

    @GetMapping
    Map<String, List<FlowOps.FlowView>> list() {
        return Map.of("items", flows.all());
    }

    @PutMapping("/{flowId}/state")
    ResponseEntity<String> change(@PathVariable String flowId, @RequestHeader("Idempotency-Key") UUID key,
                                  @RequestHeader("X-SB-Actor-Id") String actorId,
                                  @RequestHeader("X-SB-Actor-Name") String actorName,
                                  @Valid @RequestBody StateChange body) {
        Caller caller = OpsRequests.mutator(actorId, actorName);
        FlowOps.flow(flowId); // unknown flow → 404 before the key is claimed
        OpsMutations.Request request = new OpsMutations.Request(caller, key, "API-20 PUT /flows/" + flowId + "/state",
                body, "FLOW_STATE_CHANGE", "flow", flowId, body.reason());
        return OpsRequests.json(mutations.run(request, () -> new OpsMutations.Response(200, mutations.json(
                flows.change(caller, flowId, body.state().equals("RUNNING"), body.reason(), body.expectedVersion())))));
    }
}
