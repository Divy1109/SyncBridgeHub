package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.DryRun;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.sync.api.SyncActions;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.Direction;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API-07, API-23 and API-25 behind {@link SyncActions}. */
@Service
public class SyncActionService implements SyncActions {

    /** Entities whose Salesforce record the gap fetcher can re-read ({@code SnapshotQueries.ENTITIES}). */
    private static final Set<String> RESYNCABLE = Set.of("account", "opportunity");

    private final SyncRecordRepository records;
    private final ConflictCaseRepository cases;
    private final ConflictResolutionService conflicts;
    private final FieldPolicyService policies;
    private final InboxWriter inbox;
    private final MessagingReads messaging;
    private final AuditLog audit;
    private final IdGenerator ids;
    private final ClockPort clock;

    public SyncActionService(SyncRecordRepository records, ConflictCaseRepository cases,
                             ConflictResolutionService conflicts, FieldPolicyService policies, InboxWriter inbox,
                             MessagingReads messaging, AuditLog audit, IdGenerator ids, ClockPort clock) {
        this.records = records;
        this.cases = cases;
        this.conflicts = conflicts;
        this.policies = policies;
        this.inbox = inbox;
        this.messaging = messaging;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Resync resync(UUID recordId, String direction, String reason, AuditActor actor) {
        SyncRecord r = records.findByIdForUpdate(recordId)
                .orElseThrow(() -> ApiProblemException.notFound("Sync record " + recordId));
        String blocked = resyncBlocked(r, direction);
        if (blocked != null) {
            throw ApiProblemException.invalidState(blocked);
        }
        return queue(r, reason, actor);
    }

    @Override
    @Transactional
    public @Nullable Resync resyncAfterSkip(String source, String entity, String entityId, String reason,
                                            AuditActor actor) {
        if (!source.startsWith("SF_") || !RESYNCABLE.contains(entity)) {
            return null;
        }
        SyncRecord r = records.findBySfIdForUpdate(entity, entityId).orElse(null);
        if (r == null || r.status() == SyncStatus.SF_DELETED) {
            return null;
        }
        return queue(r, "after skip: " + reason, actor);
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewResync(UUID recordId, String direction) {
        SyncRecord r = records.findById(recordId)
                .orElseThrow(() -> ApiProblemException.notFound("Sync record " + recordId));
        String blocked = resyncBlocked(r, direction);
        if (blocked != null) {
            return DryRun.blocked("invalid-state", blocked);
        }
        List<String> effects = new ArrayList<>();
        MessagingReads.EntityKey key = new MessagingReads.EntityKey(r.entity(), String.valueOf(r.sfId()));
        messaging.waitingResync(key).ifPresentOrElse(
                w -> effects.add("join RESYNC inbox event " + w.id() + ", which is still waiting for its fetch; "
                        + "no new inbox event"),
                () -> effects.add("queue a RESYNC inbox event for " + r.entity() + " " + r.sfId()
                        + " after its earlier events"));
        effects.add("re-read " + r.entity() + " " + r.sfId() + " from Salesforce on the REPAIR lane and apply it "
                + "through the field policies (ERP commands only for groups that differ)");
        messaging.firstQuarantined(key)
                .ifPresent(id -> effects.add("wait for quarantined inbox event " + id
                        + ", which blocks the record until it is retried or skipped"));
        return DryRun.allowed(effects, DryRun.Risk.IDEMPOTENT_REPLAY, "ERP commands for a group that already "
                + "matches are not sent; a command sent again carries its own command ID, which the ERP deduplicates.");
    }

    private @Nullable String resyncBlocked(SyncRecord r, String direction) {
        if (!direction.equals("SF_TO_ERP") && !direction.equals("ERP_TO_SF")) {
            throw new IllegalArgumentException("direction must be SF_TO_ERP or ERP_TO_SF");
        }
        if (r.status() == SyncStatus.SF_DELETED) {
            return "Record " + r.id() + " is SF_DELETED";
        }
        if (direction.equals("ERP_TO_SF")) {
            return "ERP-to-Salesforce resync is not offered in v1; start a reconciliation run for " + r.entity()
                    + " (API-26), which repairs ERP-owned drift";
        }
        if (!RESYNCABLE.contains(r.entity()) || r.sfId() == null) {
            return "Records of " + r.entity() + " are owned by the ERP; start a reconciliation run (API-26)";
        }
        return null;
    }

    /**
     * Queues the resync, or joins the one still waiting for its fetch (FC-53): every caller holds the sync record's
     * row lock, so two resyncs of one record cannot both miss the waiting row, and a row the fetcher has not claimed
     * has not been read yet, so its read is later than this request.
     */
    private Resync queue(SyncRecord r, String reason, AuditActor actor) {
        String sfId = String.valueOf(r.sfId());
        MessagingReads.EntityKey key = new MessagingReads.EntityKey(r.entity(), sfId);
        MessagingReads.QueuedEvent waiting = messaging.waitingResync(key).orElse(null);
        long id;
        UUID corr;
        if (waiting != null) {
            id = waiting.id();
            UUID waitingCorr = waiting.correlationId();
            corr = waitingCorr == null ? ids.newId() : waitingCorr;
        } else {
            String eventId = "resync:" + ids.newId();
            corr = ids.newId();
            inbox.store(List.of(new NewInboxEvent(InboxSource.HUB_COMMAND, eventId, null, null, r.entity(), sfId,
                    "RESYNC", clock.now(), null, actor.id(), null, List.of(), null, "{}", corr,
                    InboxStatus.NEEDS_FETCH, null, "resync requested: " + reason)));
            id = messaging.inboxEventId(InboxSource.HUB_COMMAND.name(), eventId).orElseThrow();
        }
        Long blockedBy = messaging.firstQuarantined(key).orElse(null);
        audit.append(new AuditEntry(actor, "RECORD_RESYNC_REQUESTED", "sync_record", r.id().toString(), reason, null,
                "{\"inboxEventId\":" + id + ",\"direction\":\"SF_TO_ERP\",\"joinedWaiting\":" + (waiting != null)
                        + "}", "SUCCEEDED", null, corr));
        return new Resync(id, "NEEDS_FETCH", blockedBy);
    }

    @Override
    @Transactional
    public UUID resolveConflict(UUID caseId, String resolution, @Nullable Map<String, @Nullable String> customValues,
                                String reason, long expectedVersion, AuditActor actor) {
        return conflicts.resolve(caseId, expectedVersion, choice(resolution), customValues, reason, actor).id();
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewResolution(UUID caseId, String resolution, @Nullable Long expectedVersion) {
        ConflictCase.Choice choice = choice(resolution);
        ConflictCase c = cases.find(caseId).orElseThrow(() -> ApiProblemException.notFound("Conflict case " + caseId));
        if (c.status() != ConflictCase.Status.OPEN) {
            return DryRun.blocked("invalid-state", "Conflict case " + caseId + " is " + c.status());
        }
        if (expectedVersion != null && c.version() != expectedVersion) {
            return DryRun.blocked("conflict-changed", "Conflict case " + caseId + " is now version " + c.version());
        }
        if (c.type() != ConflictCase.Type.FIELD_CONFLICT || choice == ConflictCase.Choice.NO_ACTION
                || !AddressSync.GROUP.equals(c.fieldGroup())) {
            return DryRun.blocked("invalid-state", "No " + resolution + " resolution for a " + c.type() + " case");
        }
        SyncRecord r = records.findById(c.syncRecordId()).orElseThrow();
        GroupState g = r.group(AddressSync.GROUP);
        List<String> effects = new ArrayList<>();
        effects.add("close conflict case " + caseId + " RESOLVED with " + choice);
        if (choice == ConflictCase.Choice.CUSTOM) {
            effects.add("set the base of " + AddressSync.GROUP + " to the custom values, write them to Salesforce "
                    + "and send UpsertCustomerAddress to the ERP where they differ");
        } else {
            SideState chosen = choice == ConflictCase.Choice.TAKE_SALESFORCE ? g.sf() : g.erp();
            if (chosen == null || chosen.values() == null) {
                return DryRun.blocked("validation-failed", "The " + choice + " side has no stored values");
            }
            String hash = GroupHash.of(chosen.values());
            effects.add("set the base of " + AddressSync.GROUP + " to the " + (choice == ConflictCase.Choice.TAKE_ERP
                    ? "ERP" : "Salesforce") + " values");
            if (g.sf() == null || !g.sf().hash().equals(hash)) {
                effects.add("write the address to Salesforce " + r.entity() + " " + r.sfId() + " (LIVE lane)");
            }
            if (g.erp() == null || !g.erp().hash().equals(hash)) {
                effects.add("send UpsertCustomerAddress for " + r.erpId() + " to syncbridge-erp-commands.fifo");
            }
        }
        return DryRun.allowed(effects, DryRun.Risk.NONE, "Each side is written once with the chosen values; a "
                + "side that already holds them is not written.");
    }

    @Override
    @Transactional
    public void changePolicy(String entity, String fieldGroup, String strategy, @Nullable String sourceOfTruth,
                             String direction, int skewToleranceMs, boolean enabled, String reason,
                             long expectedVersion, AuditActor actor) {
        if (policies.all().stream().noneMatch(p -> p.entity().equals(entity) && p.fieldGroup().equals(fieldGroup))) {
            throw ApiProblemException.notFound("Field policy " + entity + "/" + fieldGroup);
        }
        if (skewToleranceMs < 0 || skewToleranceMs > 60_000) {
            throw new IllegalArgumentException("skewToleranceMs must be between 0 and 60000");
        }
        Strategy s = parse(Strategy.class, strategy, "strategy");
        if (s == Strategy.SOURCE_OF_TRUTH && sourceOfTruth == null) {
            throw new IllegalArgumentException("SOURCE_OF_TRUTH needs sourceOfTruth");
        }
        Side owner = sourceOfTruth == null ? null : parse(Side.class, sourceOfTruth, "sourceOfTruth");
        policies.change(entity, fieldGroup, s, owner, parse(Direction.class, direction, "direction"),
                Duration.ofMillis(skewToleranceMs), enabled, reason, actor, expectedVersion);
    }

    private static ConflictCase.Choice choice(String resolution) {
        return parse(ConflictCase.Choice.class, resolution, "resolution");
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " must be one of "
                    + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }
}
