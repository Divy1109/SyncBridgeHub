package dev.syncbridge.sync.application;

import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.saga.api.OrderSagas;
import dev.syncbridge.sync.api.ReconSupport;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/** {@link ReconSupport} for the recon module (CMP-08). */
public class ReconSupportService implements ReconSupport {

    private final SyncRecordRepository records;
    private final ConflictCaseRepository cases;
    private final FieldPolicyService policies;
    private final OrderSagas sagas;
    private final MasterDataSettings settings;
    private final IdGenerator ids;
    private final FieldConflicts conflicts;

    public ReconSupportService(SyncRecordRepository records, ConflictCaseRepository cases, FieldPolicyService policies,
                               OrderSagas sagas, MasterDataSettings settings, IdGenerator ids,
                               FieldConflicts conflicts) {
        this.conflicts = conflicts;
        this.records = records;
        this.cases = cases;
        this.policies = policies;
        this.sagas = sagas;
        this.settings = settings;
        this.ids = ids;
    }

    @Override
    public Canonical canonical(String entity, String group, Map<String, @Nullable String> values) {
        Map<String, @Nullable String> v = switch (group) {
            case AddressSync.GROUP -> new CanonicalAddress(values.get("street"), values.get("city"),
                    values.get("state"), values.get("postal_code"), values.get("country")).toValues();
            default -> new LinkedHashMap<>(values);
        };
        return new Canonical(v, GroupHash.of(v));
    }

    @Override
    public Optional<RecordView> bySfId(String entity, String sfId) {
        return records.seenBySfId(entity, sfId).map(this::view);
    }

    @Override
    public Optional<RecordView> byErpId(String entity, String erpId) {
        return records.seenByErpId(entity, erpId).map(this::view);
    }

    private RecordView view(SyncRecordRepository.Seen s) {
        SyncRecord r = s.record();
        Map<String, @Nullable String> bases = new LinkedHashMap<>();
        boolean pending = false;
        for (Map.Entry<String, GroupState> g : r.groups().entrySet()) {
            bases.put(g.getKey(), g.getValue().baseHash());
            pending |= g.getValue().pending() != null && !g.getValue().pending().isEmpty();
            pending |= g.getValue().erpInFlight() != null;
        }
        boolean saga = "opportunity".equals(r.entity()) && r.sfId() != null && sagas.inProgress(r.sfId());
        return new RecordView(r.id(), r.entity(), r.sfId(), r.erpId(), s.updatedAt(), bases,
                pending || s.openCase() || saga, r.status() == dev.syncbridge.sync.domain.SyncStatus.SF_DELETED);
    }

    @Override
    public Optional<String> sourceOfTruth(String entity, String group) {
        return policies.find(entity, group).filter(FieldPolicy::enabled)
                .filter(p -> p.strategy() == Strategy.SOURCE_OF_TRUTH && p.sourceOfTruth() != null)
                .map(p -> p.sourceOfTruth().name());
    }

    @Override
    public boolean orderLive(String opportunityId) {
        return sagas.orderLive(opportunityId);
    }

    @Override
    public boolean orderSagaExists(String opportunityId) {
        return sagas.exists(opportunityId);
    }

    @Override
    public @Nullable String standardPricebookId() {
        return settings.standardPricebookId();
    }

    @Override
    public boolean multiCurrency() {
        return settings.multiCurrency();
    }

    @Override
    @Transactional
    public UUID openDriftCase(String entity, @Nullable String sfId, @Nullable String erpId, String group,
                              Map<String, @Nullable String> sfValues, Map<String, @Nullable String> erpValues,
                              UUID correlationId) {
        // lock order (docs/13 §2.2): the record (level 4) before its case (level 5)
        Optional<SyncRecord> found = sfId != null ? records.findBySfIdForUpdate(entity, sfId)
                : erpId != null ? records.findByErpIdForUpdate(entity, erpId) : Optional.empty();
        SyncRecord r = found.orElseThrow(() -> new SyncBridgeException(ErrorCode.NOT_FOUND,
                "no sync record for " + entity + " " + (sfId != null ? sfId : erpId)));
        GroupState held = r.group(group);
        // what reconciliation read is now each side's last known state, so a resolution writes the right value;
        // versions and source times stay as the events left them (they order later events, BR-10)
        GroupState seen = new GroupState(held.baseHash(), observed(held.sf(), canonical(entity, group, sfValues)),
                observed(held.erp(), canonical(entity, group, erpValues)), held.base(), held.pending(),
                held.erpInFlight());
        if (!records.update(r.withGroup(group, seen))) {
            throw new dev.syncbridge.platform.domain.OptimisticConflictException("sync_record " + r.id());
        }
        Optional<ConflictCase> open = cases.findOpenForUpdate(r.id(), ConflictCase.Type.FIELD_CONFLICT, group);
        if (open.isPresent()) {
            ConflictCase updated = open.get().withLatest(seen, null);
            if (!cases.updateValues(updated)) {
                throw new dev.syncbridge.platform.domain.OptimisticConflictException("conflict_case " + updated.id());
            }
            return updated.id();
        }
        Strategy strategy = policies.find(entity, group).map(FieldPolicy::strategy).orElse(Strategy.LAST_WRITER_WINS);
        ConflictCase c = ConflictCase.openField(ids.newId(), r.id(), entity, group, seen, strategy, null,
                correlationId);
        if (!cases.insert(c)) {
            throw new dev.syncbridge.platform.domain.OptimisticConflictException("conflict_case " + c.id());
        }
        conflicts.refreshOpen();
        return c.id();
    }

    private static SideState observed(@Nullable SideState held, Canonical now) {
        return new SideState(now.hash(), held == null ? null : held.sourceTs(), held == null ? null : held.version(),
                now.values());
    }

    @Override
    public Optional<String> caseStatus(UUID caseId) {
        return cases.find(caseId).map(c -> c.status().name());
    }
}
