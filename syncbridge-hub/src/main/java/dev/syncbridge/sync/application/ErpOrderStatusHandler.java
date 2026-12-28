package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sync.domain.ErpOrderStatusChange;
import dev.syncbridge.sync.domain.OrderStatus;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * MSG-10 {@code SalesOrderStatusChanged} (UC-05, FR-15, TS-003): the ERP status reaches
 * {@code Opportunity.SB_ERP_Order_Status__c}. An older version is {@code STALE} (FC-09) and so is a status that would
 * move backwards (BR-10), so Salesforce never shows a regression.
 */
@Component
public class ErpOrderStatusHandler implements InboxHandler<ErpOrderStatusChange> {

    static final String ENTITY = "opportunity";
    static final String GROUP = "erp_status"; // field_policy opportunity/erp_status

    private final SyncRecordRepository records;
    private final SfWriteQueue writes;
    private final IdGenerator ids;
    private final ClockPort clock;

    public ErpOrderStatusHandler(SyncRecordRepository records, SfWriteQueue writes, IdGenerator ids, ClockPort clock) {
        this.records = records;
        this.writes = writes;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Class<ErpOrderStatusChange> type() {
        return ErpOrderStatusChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, ErpOrderStatusChange c) {
        SyncRecord r = records.findByErpIdForUpdate(ENTITY, c.orderId())
                .or(() -> records.findBySfIdForUpdate(ENTITY, c.externalRef())).orElse(null);
        boolean created = r == null;
        if (created) {
            r = SyncRecord.newFromErp(ids.newId(), ENTITY, c.orderId(), c.externalRef());
        } else if (r.erpId() == null) {
            r = r.withErp(c.orderId(), null);
        } else if (!r.erpId().equals(c.orderId())) {
            return new Outcome(InboxStatus.SKIPPED, "Opportunity " + c.externalRef() + " belongs to ERP order "
                    + r.erpId() + ", not " + c.orderId());
        }
        Outcome stale = ErpOwnedChanges.staleness(r, c.version());
        if (stale != null) {
            return stale;
        }
        SideState held = r.group(GROUP).erp();
        OrderStatus previous = held == null || held.values() == null ? null
                : OrderStatus.parse(held.values().get("erp_order_status"));
        if (!c.status().canFollow(previous)) {
            // BR-10: a newer version cannot move the status back; the version is taken, the status is not
            ErpOwnedChanges.save(records, r.withErpVersion(c.version()), created);
            return new Outcome(InboxStatus.STALE, "BR-10: " + c.status() + " cannot follow " + previous);
        }
        writes.enqueue(new SfWriteRequest("Opportunity", c.externalRef(),
                // FC-45: the status write also says when the record was last synced
                Map.of("SB_ERP_Order_Status__c", c.status().name(), "SB_Last_Synced_At__c", clock.now().toString()),
                WriteLane.LIVE,
                ErpOwnedChanges.origin(r, GROUP), claim.correlationId()));
        r = ErpOwnedChanges.recordErp(r, GROUP, Map.of("erp_order_id", c.orderId(), "erp_order_status",
                c.status().name()), c.occurredAt(), c.version());
        ErpOwnedChanges.save(records, r, created);
        return Outcome.processed("order status " + (previous == null ? "" : previous + " → ") + c.status());
    }
}
