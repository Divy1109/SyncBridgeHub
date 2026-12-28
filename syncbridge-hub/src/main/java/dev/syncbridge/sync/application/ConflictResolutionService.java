package dev.syncbridge.sync.application;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.PendingWrite;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.ValidationException;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/**
 * An operator decides a {@code FIELD_CONFLICT} case (API-23, FR-13, UC-09) in one transaction: the base becomes the
 * chosen value, each side that holds another value gets exactly one write (a {@code LIVE} Salesforce write request,
 * an MSG-07 command to the ERP), the case is {@code RESOLVED} and {@code CONFLICT_RESOLVED} is audited without the
 * address values (PII). The case version is checked (RC-08): an event that changed the group meanwhile updated the
 * case, so a stale decision is refused with {@code OPTIMISTIC_CONFLICT} (409 {@code conflict-changed}).
 */
public class ConflictResolutionService {

    private final ConflictCaseRepository cases;
    private final SyncRecordRepository records;
    private final AddressSync address;
    private final FieldConflicts conflicts;
    private final AuditLog audit;
    private final ClockPort clock;

    public ConflictResolutionService(ConflictCaseRepository cases, SyncRecordRepository records, AddressSync address,
                                     FieldConflicts conflicts, AuditLog audit, ClockPort clock) {
        this.cases = cases;
        this.records = records;
        this.address = address;
        this.conflicts = conflicts;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public ConflictCase resolve(UUID caseId, long expectedVersion, ConflictCase.Choice choice,
                                @Nullable Map<String, @Nullable String> customValues, String reason, AuditActor actor) {
        if (reason.strip().length() < 10 || reason.length() > 500) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "reason", "must be 10 to 500 characters");
        }
        ConflictCase seen = cases.find(caseId).orElseThrow(() -> new SyncBridgeException(ErrorCode.NOT_FOUND,
                "no conflict case " + caseId));
        if (seen.type() != ConflictCase.Type.FIELD_CONFLICT) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "order cases are resolved with T-5.4");
        }
        if (choice == ConflictCase.Choice.NO_ACTION) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "resolution", "NO_ACTION is for order cases");
        }
        // lock order (docs/13 §2.2): the record (level 4) before its case (level 5)
        SyncRecord r = records.findByIdForUpdate(seen.syncRecordId()).orElseThrow(() -> new SyncBridgeException(
                ErrorCode.NOT_FOUND, "no sync record for case " + caseId));
        ConflictCase c = cases.findForUpdate(caseId).orElseThrow();
        if (c.status() != ConflictCase.Status.OPEN) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "case " + caseId + " is " + c.status());
        }
        if (c.version() != expectedVersion) {
            throw new OptimisticConflictException("conflict_case " + caseId + " (now version " + c.version() + ")");
        }
        String group = java.util.Objects.requireNonNull(c.fieldGroup());
        if (!AddressSync.GROUP.equals(group)) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "no resolution for field group " + group);
        }
        GroupState g = r.group(group);
        Map<String, @Nullable String> chosen = switch (choice) {
            case TAKE_SALESFORCE -> known(g.sf(), "Salesforce");
            case TAKE_ERP -> known(g.erp(), "ERP");
            case CUSTOM -> custom(address.policy(), customValues);
            case NO_ACTION -> throw new IllegalStateException();
        };
        String hash = GroupHash.of(chosen);
        UUID corr = c.correlationId();
        g = g.withoutPending().withBase(hash, chosen);
        String ref = "conflict:" + caseId;
        SideState sf = g.sf();
        // FC-50: an overwritten Salesforce value is not what Salesforce holds (the hub's write is)
        if (sf == null || !sf.heldHash().equals(hash)) {
            g = g.withPending(new PendingWrite(Side.SALESFORCE, hash, chosen));
            address.writeToSalesforce(r, chosen, WriteOrigin.Kind.OPERATOR, ref, corr);
        }
        SideState erp = g.erp();
        if (erp == null || !erp.hash().equals(hash)) {
            g = g.withPending(new PendingWrite(Side.ERP, hash, chosen));
            g = address.sendToErpIfIdle(r, g, corr); // an in-flight command's outcome sends it otherwise
        }
        if (!records.update(r.withGroup(group, g))) {
            throw new OptimisticConflictException("sync_record " + r.id());
        }
        if (!cases.close(caseId, c.version(), ConflictCase.Status.RESOLVED, choice, chosen, reason, actorName(actor),
                clock.now())) {
            throw new OptimisticConflictException("conflict_case " + caseId);
        }
        conflicts.refreshOpen();
        audit.append(new AuditEntry(actor, "CONFLICT_RESOLVED", "conflict_case", caseId.toString(), reason,
                "{\"status\":\"OPEN\",\"version\":" + c.version() + "}",
                "{\"status\":\"RESOLVED\",\"resolution\":\"" + choice + "\"}", "SUCCEEDED", null, corr));
        return cases.find(caseId).orElseThrow();
    }

    private static Map<String, @Nullable String> known(@Nullable SideState side, String name) {
        if (side == null || side.values() == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "resolution",
                    "the " + name + " value is not known to the hub; choose CUSTOM");
        }
        return side.values();
    }

    /** {@code customValues} must hold exactly the group's fields and pass canonical validation (API-23). */
    private static Map<String, @Nullable String> custom(FieldPolicy policy,
                                                       @Nullable Map<String, @Nullable String> values) {
        if (values == null || !new HashSet<>(policy.fields()).equals(values.keySet())) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "customValues",
                    "must contain exactly " + policy.fields());
        }
        CanonicalAddress a = CanonicalAddress.fromValues(values);
        if (!a.isDeliverable()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "customValues",
                    "street, city and an ISO alpha-2 country are required");
        }
        return a.toValues();
    }

    private static String actorName(AuditActor actor) {
        return actor.id() != null ? actor.id() : actor.type();
    }
}
