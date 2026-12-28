package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.ingest.api.BackfillRequests;
import dev.syncbridge.messaging.api.DlqMessages;
import dev.syncbridge.messaging.api.InboxActions;
import dev.syncbridge.ops.application.Caller;
import dev.syncbridge.ops.application.OpsMutations;
import dev.syncbridge.ops.application.OpsReads;
import dev.syncbridge.platform.api.DryRun;
import dev.syncbridge.recon.api.ReconActions;
import dev.syncbridge.saga.api.SagaActions;
import dev.syncbridge.salesforce.api.GovernorActions;
import dev.syncbridge.sync.api.SyncActions;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The recovery and admin mutations of docs/11 §4 (T-6.4): API-03, 07, 09, 10, 13, 14, 17, 18, 23, 25, 26, 30, 31,
 * 35. Each runs in TX-09 through {@link OpsMutations} (API-30 in two phases: it reads both systems); the module
 * service audits its success. The recovery mutations answer {@code ?dryRun=true} with a preview (FR-44).
 */
@RestController
@RequestMapping("/api/v1")
class ActionController {

    private static final String REASON = "must be 10 to 500 characters";

    record Reason(@NotNull @Size(min = 10, max = 500, message = REASON) String reason) {
    }

    record VersionedReason(@NotNull @Size(min = 10, max = 500, message = REASON) String reason,
                           @NotNull Long expectedVersion) {
    }

    record Backfill(@NotNull @Pattern(regexp = "account|opportunity") String entity, @NotNull Instant windowStart,
                    @NotNull Instant windowEnd, @NotNull @Size(min = 10, max = 500, message = REASON) String reason) {
    }

    record Resync(@NotNull @Pattern(regexp = "SF_TO_ERP|ERP_TO_SF") String direction,
                  @NotNull @Size(min = 10, max = 500, message = REASON) String reason) {
    }

    record Resolution(@NotNull @Pattern(regexp = "TAKE_SALESFORCE|TAKE_ERP|CUSTOM|NO_ACTION") String resolution,
                      @Nullable Map<String, @Nullable String> customValues,
                      @NotNull @Size(min = 10, max = 500, message = REASON) String reason,
                      @NotNull Long expectedVersion) {
    }

    record Policy(@NotNull @Pattern(regexp = "SOURCE_OF_TRUTH|LAST_WRITER_WINS|MANUAL_REVIEW") String strategy,
                  @Nullable @Pattern(regexp = "SALESFORCE|ERP") String sourceOfTruth,
                  @NotNull @Pattern(regexp = "BIDIRECTIONAL|SF_TO_ERP|ERP_TO_SF") String direction,
                  @NotNull @Min(0) @Max(60_000) Integer skewToleranceMs, @NotNull Boolean enabled,
                  @NotNull @Size(min = 10, max = 500, message = REASON) String reason, @NotNull Long expectedVersion) {
    }

    record ReconRun(@NotEmpty List<@NotBlank String> scope,
                    @NotNull @Size(min = 10, max = 500, message = REASON) String reason) {
    }

    record Share(@NotNull @Min(1) @Max(90) Integer sharePercent,
                 @NotNull @Size(min = 10, max = 500, message = REASON) String reason, @NotNull Long expectedVersion) {
    }

    private final OpsMutations mutations;
    private final OpsReads reads;
    private final InboxActions inbox;
    private final DlqMessages dlq;
    private final SagaActions sagas;
    private final SyncActions sync;
    private final BackfillRequests backfills;
    private final ReconActions recon;
    private final GovernorActions governor;

    ActionController(OpsMutations mutations, OpsReads reads, InboxActions inbox, DlqMessages dlq, SagaActions sagas,
                     SyncActions sync, BackfillRequests backfills, ReconActions recon, GovernorActions governor) {
        this.mutations = mutations;
        this.reads = reads;
        this.inbox = inbox;
        this.dlq = dlq;
        this.sagas = sagas;
        this.sync = sync;
        this.backfills = backfills;
        this.recon = recon;
        this.governor = governor;
    }

    /** The headers every mutation carries. */
    record Headers(@Nullable String key, @Nullable String actorId, @Nullable String actorName) {
        /** Headers are checked before the body, as Spring binds them for the flow endpoint. */
        Headers {
            OpsRequests.key(key);
            OpsRequests.mutatorOrMissing(actorId, actorName);
        }
    }

    // ---- API-03 · API-26 · API-25 · API-35: requests and admin changes (no dry run) ------------------------------

    @PostMapping("/backfills")
    ResponseEntity<String> backfill(@RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                    @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                    @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                    @RequestBody(required = false) @Nullable String json) {
        Headers h = new Headers(key, actorId, actorName);
        Backfill b = OpsRequests.body(json, Backfill.class);
        return run(h, "API-03 POST /backfills", b, "BACKFILL_REQUESTED", "backfill_run", b.entity(), b.reason(),
                c -> {
                    UUID id = backfills.request(b.entity(), b.windowStart(), b.windowEnd(), b.reason(), c.auditActor());
                    return new OpsMutations.Response(202, mutations.json(reads.backfill(id)));
                }, "/api/v1/backfills/");
    }

    @PostMapping("/reconciliation-runs")
    ResponseEntity<String> reconRun(@RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                    @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                    @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                    @RequestBody(required = false) @Nullable String json) {
        Headers h = new Headers(key, actorId, actorName);
        ReconRun b = OpsRequests.body(json, ReconRun.class);
        return run(h, "API-26 POST /reconciliation-runs", b, "RECONCILIATION_REQUESTED", "reconciliation_run",
                String.join(",", b.scope()), b.reason(), c -> {
                    UUID id = recon.requestRun(b.scope(), b.reason(), c.auditActor());
                    return new OpsMutations.Response(202, mutations.json(reads.reconRun(id)));
                }, "/api/v1/reconciliation-runs/");
    }

    @PutMapping("/field-policies/{entity}/{fieldGroup}")
    ResponseEntity<String> policy(@PathVariable String entity, @PathVariable String fieldGroup,
                                  @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                  @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                  @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                  @RequestBody(required = false) @Nullable String json) {
        Headers h = new Headers(key, actorId, actorName);
        Policy b = OpsRequests.body(json, Policy.class);
        return run(h, "API-25 PUT /field-policies/" + entity + "/" + fieldGroup, b, "POLICY_CHANGED", "field_policy",
                entity + "." + fieldGroup, b.reason(), c -> {
                    sync.changePolicy(entity, fieldGroup, b.strategy(), b.sourceOfTruth(), b.direction(),
                            b.skewToleranceMs(), b.enabled(), b.reason(), b.expectedVersion(), c.auditActor());
                    Map<String, Object> after = reads.fieldPolicies().stream()
                            .filter(p -> entity.equals(p.get("entity")) && fieldGroup.equals(p.get("fieldGroup")))
                            .findFirst().orElseThrow();
                    return new OpsMutations.Response(200, mutations.json(after));
                }, null);
    }

    @PutMapping("/governor/share")
    ResponseEntity<String> share(@RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                 @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                 @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                 @RequestBody(required = false) @Nullable String json) {
        Headers h = new Headers(key, actorId, actorName);
        Share b = OpsRequests.body(json, Share.class);
        return run(h, "API-35 PUT /governor/share", b, "GOVERNOR_SHARE_CHANGED", "api_budget", "GLOBAL", b.reason(),
                c -> {
                    governor.changeShare(b.sharePercent(), b.reason(), b.expectedVersion(), c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(reads.governorFor(true)));
                }, null);
    }

    // ---- API-07 · API-09 · API-10: records and inbox events ------------------------------------------------------

    @PostMapping("/sync-records/{id}/resync")
    ResponseEntity<String> resync(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                  @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                  @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                  @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                  @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            Object direction = OpsRequests.dryRunBody(json).getOrDefault("direction", "SF_TO_ERP");
            return preview(() -> sync.previewResync(id, String.valueOf(direction)));
        }
        Headers h = new Headers(key, actorId, actorName);
        Resync b = OpsRequests.body(json, Resync.class);
        return run(h, "API-07 POST /sync-records/" + id + "/resync", b, "RECORD_RESYNC_REQUESTED", "sync_record",
                id.toString(), b.reason(), c -> new OpsMutations.Response(202,
                        mutations.json(sync.resync(id, b.direction(), b.reason(), c.auditActor()))), null);
    }

    @PostMapping("/inbox-events/{id}/retry")
    ResponseEntity<String> inboxRetry(@PathVariable long id, @RequestParam(defaultValue = "false") boolean dryRun,
                                      @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                      @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                      @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                      @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> inbox.previewRetry(id));
        }
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        return run(h, "API-09 POST /inbox-events/" + id + "/retry", b, "INBOX_EVENT_RETRIED", "inbox_event",
                Long.toString(id), b.reason(), c -> {
                    inbox.retry(id, b.reason(), c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(reads.inboxEvent(id)));
                }, null);
    }

    @PostMapping("/inbox-events/{id}/skip")
    ResponseEntity<String> inboxSkip(@PathVariable long id, @RequestParam(defaultValue = "false") boolean dryRun,
                                     @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                     @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                     @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                     @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> inbox.previewSkip(id));
        }
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        return run(h, "API-10 POST /inbox-events/" + id + "/skip", b, "INBOX_EVENT_SKIPPED", "inbox_event",
                Long.toString(id), b.reason(), c -> {
                    InboxActions.Skipped skipped = inbox.skip(id, b.reason(), c.auditActor());
                    SyncActions.Resync resync = sync.resyncAfterSkip(skipped.source(), skipped.entity(),
                            skipped.entityId(), b.reason(), c.auditActor());
                    Map<String, Object> out = new LinkedHashMap<>(reads.inboxEvent(id));
                    out.put("warning", "Later events for this record will now be applied; run a resync or "
                            + "reconciliation to check for drift.");
                    out.put("resync", resync);
                    return new OpsMutations.Response(200, mutations.json(out));
                }, null);
    }

    // ---- API-13 · API-14: sagas ------------------------------------------------------------------------------------

    @PostMapping("/sagas/{id}/retry")
    ResponseEntity<String> sagaRetry(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                     @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                     @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                     @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                     @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> sagas.previewRetry(id, version(OpsRequests.dryRunBody(json))));
        }
        Headers h = new Headers(key, actorId, actorName);
        VersionedReason b = OpsRequests.body(json, VersionedReason.class);
        return run(h, "API-13 POST /sagas/" + id + "/retry", b, "SAGA_STEP_RETRIED", "saga", id.toString(),
                b.reason(), c -> {
                    sagas.retryStep(id, b.reason(), b.expectedVersion(), c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(reads.saga(id)));
                }, null);
    }

    @PostMapping("/sagas/{id}/compensation")
    ResponseEntity<String> compensate(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                      @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                      @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                      @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                      @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> sagas.previewCompensation(id, version(OpsRequests.dryRunBody(json))));
        }
        Headers h = new Headers(key, actorId, actorName);
        VersionedReason b = OpsRequests.body(json, VersionedReason.class);
        return run(h, "API-14 POST /sagas/" + id + "/compensation", b, "SAGA_COMPENSATION_FORCED", "saga",
                id.toString(), b.reason(), c -> {
                    sagas.compensate(id, b.reason(), b.expectedVersion(), c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(reads.saga(id)));
                }, null);
    }

    // ---- API-17 · API-18: DLQ --------------------------------------------------------------------------------------

    @PostMapping("/dlq-messages/{id}/replay")
    ResponseEntity<String> replay(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                  @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                  @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                  @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                  @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> dlq.previewReplay(id));
        }
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        return run(h, "API-17 POST /dlq-messages/" + id + "/replay", b, "DLQ_REPLAYED", "dlq_message",
                id.toString(), b.reason(), c -> new OpsMutations.Response(202,
                        mutations.json(dlq.replay(id, b.reason(), c.auditActor(), null))), null);
    }

    @PostMapping("/dlq-messages/{id}/discard")
    ResponseEntity<String> discard(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                   @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                   @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                   @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                   @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> dlq.previewDiscard(id));
        }
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        return run(h, "API-18 POST /dlq-messages/" + id + "/discard", b, "DLQ_DISCARDED", "dlq_message",
                id.toString(), b.reason(), c -> {
                    dlq.discard(id, b.reason(), c.auditActor(), null);
                    return new OpsMutations.Response(200, mutations.json(Map.of("id", id.toString(),
                            "status", "DISCARDED", "warning", "The affected record may now differ between the "
                                    + "systems; run a reconciliation to check.")));
                }, null);
    }

    // ---- API-23: conflicts ----------------------------------------------------------------------------------------

    @PostMapping("/conflicts/{id}/resolution")
    ResponseEntity<String> resolve(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                   @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                   @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                   @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                   @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            Map<String, Object> d = OpsRequests.dryRunBody(json);
            Object resolution = d.get("resolution");
            if (resolution == null) {
                throw new IllegalArgumentException("resolution is required for a dry run");
            }
            return preview(() -> sync.previewResolution(id, String.valueOf(resolution), version(d)));
        }
        Headers h = new Headers(key, actorId, actorName);
        Resolution b = OpsRequests.body(json, Resolution.class);
        return run(h, "API-23 POST /conflicts/" + id + "/resolution", b, "CONFLICT_RESOLVED", "conflict_case",
                id.toString(), b.reason(), c -> {
                    sync.resolveConflict(id, b.resolution(), b.customValues(), b.reason(), b.expectedVersion(),
                            c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(reads.conflict(id)));
                }, null);
    }

    // ---- API-30 · API-31: reconciliation diffs --------------------------------------------------------------------

    @PostMapping("/reconciliation-diffs/{id}/repair")
    ResponseEntity<String> repair(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean dryRun,
                                  @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                  @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                  @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                  @RequestBody(required = false) @Nullable String json) {
        if (dryRun) {
            return preview(() -> recon.previewRepair(id));
        }
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        Caller c = OpsRequests.mutatorOrMissing(h.actorId(), h.actorName());
        OpsMutations.Request r = new OpsMutations.Request(c, OpsRequests.key(h.key()),
                "API-30 POST /reconciliation-diffs/" + id + "/repair", b, "DIFF_REPAIR_REQUESTED",
                "reconciliation_diff", id.toString(), b.reason());
        return OpsRequests.json(mutations.runTwoPhase(r, () -> new OpsMutations.Response(202,
                mutations.json(recon.repair(id, b.reason(), c.auditActor())))));
    }

    @PostMapping("/reconciliation-diffs/{id}/dismissal")
    ResponseEntity<String> dismiss(@PathVariable UUID id,
                                   @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String key,
                                   @RequestHeader(name = "X-SB-Actor-Id", required = false) @Nullable String actorId,
                                   @RequestHeader(name = "X-SB-Actor-Name", required = false) @Nullable String actorName,
                                   @RequestBody(required = false) @Nullable String json) {
        Headers h = new Headers(key, actorId, actorName);
        Reason b = OpsRequests.body(json, Reason.class);
        return run(h, "API-31 POST /reconciliation-diffs/" + id + "/dismissal", b, "DIFF_DISMISSED",
                "reconciliation_diff", id.toString(), b.reason(), c -> {
                    recon.dismiss(id, b.reason(), c.auditActor());
                    return new OpsMutations.Response(200, mutations.json(Map.of("id", id.toString(),
                            "status", "DISMISSED")));
                }, null);
    }

    // ---- shared --------------------------------------------------------------------------------------------------

    private ResponseEntity<String> run(Headers h, String endpoint, Object body, String action, String targetType,
                                       String targetId, String reason, Function<Caller, OpsMutations.Response> act,
                                       @Nullable String locationPrefix) {
        Caller caller = OpsRequests.mutatorOrMissing(h.actorId(), h.actorName());
        UUID key = OpsRequests.key(h.key());
        OpsMutations.Response r = mutations.run(new OpsMutations.Request(caller, key, endpoint, body, action,
                targetType, targetId, reason), () -> act.apply(caller));
        ResponseEntity<String> out = OpsRequests.json(r);
        if (locationPrefix != null && r.status() < 300) {
            String id = String.valueOf(mutations.idOf(r.json()));
            return ResponseEntity.status(out.getStatusCode()).headers(out.getHeaders())
                    .header("Location", locationPrefix + id).body(out.getBody());
        }
        return out;
    }

    private ResponseEntity<String> preview(Supplier<DryRun> dryRun) {
        OpsRequests.reader(null, null); // the route table already checked the role; this asserts a token subject
        return ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(mutations.json(dryRun.get()));
    }

    private static @Nullable Long version(Map<String, Object> body) {
        Object v = body.get("expectedVersion");
        return v instanceof Number n ? n.longValue() : null;
    }
}
