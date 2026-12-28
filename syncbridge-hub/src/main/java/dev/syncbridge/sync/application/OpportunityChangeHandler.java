package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.saga.api.OrderSagas;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.OpportunityChange;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Opportunity CDC after the order went to the ERP (T-5.4). Orders start from {@code SB_Order_Submitted__e}, not
 * from CDC, and v1 sends nothing back to the ERP from here: a stage moved away from Closed Won opens an
 * {@code ORDER_STATE_CONFLICT} case (BR-05, TS-007) and an Amount or line change opens an
 * {@code ORDER_AMENDMENT_UNSUPPORTED} case (BR-06, TS-008), each one open case per Opportunity, kept up to date. A
 * delete marks the record {@code SF_DELETED} (BR-09). Before the order is live in the ERP the change is
 * {@code SKIPPED}; the hub's own writes are {@code ECHO} (FR-05).
 */
@Component
public class OpportunityChangeHandler implements InboxHandler<OpportunityChange> {

    private final SyncRecordRepository records;
    private final OrderSagas sagas;
    private final FieldConflicts conflicts;
    private final EchoPolicy echo;
    private final IdGenerator ids;

    public OpportunityChangeHandler(SyncRecordRepository records, OrderSagas sagas, FieldConflicts conflicts,
                                    EchoPolicy echo, IdGenerator ids) {
        this.records = records;
        this.sagas = sagas;
        this.conflicts = conflicts;
        this.echo = echo;
        this.ids = ids;
    }

    @Override
    public Class<OpportunityChange> type() {
        return OpportunityChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, OpportunityChange c) {
        String entity = ErpOrderStatusHandler.ENTITY;
        if ("DELETE".equals(c.changeType())) {
            SyncRecord r = records.findBySfIdForUpdate(entity, c.opportunityId()).orElse(null);
            if (r == null) {
                return new Outcome(InboxStatus.SKIPPED, "Opportunity delete; no sync record (BR-09)");
            }
            require(records.update(r.withStatus(SyncStatus.SF_DELETED)), r);
            return Outcome.processed("Salesforce delete recorded as SF_DELETED; nothing deleted in the ERP (BR-09)");
        }
        if (echo.isCandidate(c.commitUser(), c.changeOrigin())) {
            return new Outcome(InboxStatus.ECHO, "Opportunity change written by the hub");
        }
        boolean state = c.stageMovedFromWon();
        boolean amended = c.amountOrLinesChanged();
        if (!state && !amended) {
            return new Outcome(InboxStatus.SKIPPED, "no BR-05/BR-06 field changed (" + c.changedFields() + ")");
        }
        if (!sagas.orderLive(c.opportunityId())) {
            return new Outcome(InboxStatus.SKIPPED, "no live ERP order for this Opportunity (BR-05, BR-06 apply "
                    + "after the saga started)");
        }
        SyncRecord existing = records.findBySfIdForUpdate(entity, c.opportunityId()).orElse(null);
        SyncRecord r = existing;
        if (r == null) {
            r = SyncRecord.newFromSalesforce(ids.newId(), entity, c.opportunityId());
            require(records.insert(r), r);
        }
        Map<String, @Nullable String> erp = erpStatus(r);
        List<String> opened = new ArrayList<>();
        if (state) {
            Map<String, @Nullable String> sf = new LinkedHashMap<>();
            sf.put("stage_name", c.stageName());
            ConflictCase k = conflicts.openOrder(r, ConflictCase.Type.ORDER_STATE_CONFLICT, sf, erp,
                    c.sourceTimestamp(), claim.id(), claim.correlationId());
            opened.add("BR-05 case " + k.id() + " (stage " + c.stageName() + ")");
        }
        if (amended) {
            Map<String, @Nullable String> sf = new LinkedHashMap<>();
            sf.put("amount", c.amount());
            ConflictCase k = conflicts.openOrder(r, ConflictCase.Type.ORDER_AMENDMENT_UNSUPPORTED, sf, erp,
                    c.sourceTimestamp(), claim.id(), claim.correlationId());
            opened.add("BR-06 case " + k.id() + " (amount " + c.amount() + "; not sent to the ERP)");
        }
        return Outcome.processed(String.join("; ", opened));
    }

    private static @Nullable Map<String, @Nullable String> erpStatus(SyncRecord r) {
        SideState s = r.group(ErpOrderStatusHandler.GROUP).erp();
        if (s == null || s.values() == null) {
            return r.erpId() == null ? null : Map.of("erp_order_id", r.erpId());
        }
        Map<String, @Nullable String> m = new LinkedHashMap<>();
        m.put("erp_order_id", r.erpId());
        m.put("order_status", s.values().get("erp_order_status"));
        return m;
    }

    private static void require(boolean written, SyncRecord r) {
        if (!written) {
            throw new OptimisticConflictException("sync_record opportunity " + r.sfId());
        }
    }
}
