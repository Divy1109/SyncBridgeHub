package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sync.domain.ErpProductChange;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** MSG-12 {@code ProductUpserted} (UC-06, FR-14, TS-004): Product2 upsert by {@code SB_ERP_Product_Id__c}. */
@Component
public class ErpProductHandler implements InboxHandler<ErpProductChange> {

    static final String ENTITY = "product";
    static final String GROUP = "core"; // field_policy product/core
    static final String EXTERNAL_ID = "SB_ERP_Product_Id__c";

    private final SyncRecordRepository records;
    private final SfWriteQueue writes;
    private final IdGenerator ids;

    public ErpProductHandler(SyncRecordRepository records, SfWriteQueue writes, IdGenerator ids) {
        this.records = records;
        this.writes = writes;
        this.ids = ids;
    }

    @Override
    public Class<ErpProductChange> type() {
        return ErpProductChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, ErpProductChange c) {
        SyncRecord existing = records.findByErpIdForUpdate(ENTITY, c.productId()).orElse(null);
        SyncRecord r = existing != null ? existing : SyncRecord.newFromErp(ids.newId(), ENTITY, c.productId(), null);
        Outcome stale = ErpOwnedChanges.staleness(r, c.version());
        if (stale != null) {
            return stale;
        }
        Map<String, @Nullable Object> fields = new LinkedHashMap<>();
        fields.put("ProductCode", c.sku());
        fields.put("Name", c.name());
        fields.put("IsActive", c.active());
        writes.enqueue(SfWriteRequest.upsert("Product2", EXTERNAL_ID, c.productId(), fields, WriteLane.LIVE,
                ErpOwnedChanges.origin(r, GROUP), claim.correlationId()));
        Map<String, @Nullable String> values = new LinkedHashMap<>();
        values.put("sku", c.sku());
        values.put("name", c.name());
        values.put("active", Boolean.toString(c.active()));
        r = ErpOwnedChanges.recordErp(r, GROUP, values, c.occurredAt(), c.version())
                .withStatus(c.active() ? SyncStatus.ACTIVE : SyncStatus.ERP_DISCONTINUED);
        ErpOwnedChanges.save(records, r, existing == null);
        return Outcome.processed("Product2 " + c.productId() + " upserted at version " + c.version());
    }
}
