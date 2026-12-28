package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sync.domain.ErpPriceChange;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.ValidationException;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * MSG-13 {@code PriceChanged} (UC-06, FR-14, TS-004): standard PricebookEntry upsert by {@code SB_ERP_Price_Key__c}
 * ({@code <productId>:<currency>}, ASM-26). Until Salesforce has confirmed the entry, the write also carries what an
 * insert needs: the Product2 by its external ID, the standard pricebook and, in a multi-currency org, the currency.
 * {@code UnitPrice} is the minor units moved by the currency's digits (BigDecimal, no floating point).
 */
@Component
public class ErpPriceHandler implements InboxHandler<ErpPriceChange> {

    static final String ENTITY = "price";
    static final String GROUP = "list_price";
    static final String EXTERNAL_ID = "SB_ERP_Price_Key__c";

    private final SyncRecordRepository records;
    private final SfWriteQueue writes;
    private final IdGenerator ids;
    private final MasterDataSettings settings;

    public ErpPriceHandler(SyncRecordRepository records, SfWriteQueue writes, IdGenerator ids,
                           MasterDataSettings settings) {
        this.records = records;
        this.writes = writes;
        this.ids = ids;
        this.settings = settings;
    }

    @Override
    public Class<ErpPriceChange> type() {
        return ErpPriceChange.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, ErpPriceChange c) {
        SyncRecord existing = records.findByErpIdForUpdate(ENTITY, c.key()).orElse(null);
        SyncRecord r = existing != null ? existing : SyncRecord.newFromErp(ids.newId(), ENTITY, c.key(), null);
        Outcome stale = ErpOwnedChanges.staleness(r, c.version());
        if (stale != null) {
            return stale;
        }
        Map<String, @Nullable Object> fields = new LinkedHashMap<>();
        fields.put("UnitPrice", unitPrice(c));
        fields.put("IsActive", true);
        if (r.group(GROUP).sf() == null) {
            String pricebook = settings.standardPricebookId();
            if (pricebook == null || pricebook.isBlank()) {
                throw ValidationException.of(ErrorCode.MAPPING_MISSING, "standardPricebookId",
                        "syncbridge.sync.standard-pricebook-id is not set");
            }
            fields.put("Product2", Map.of(ErpProductHandler.EXTERNAL_ID, c.productId()));
            fields.put("Pricebook2Id", pricebook);
            if (settings.multiCurrency()) {
                fields.put("CurrencyIsoCode", c.listPrice().currency().getCurrencyCode());
            }
        }
        writes.enqueue(SfWriteRequest.upsert("PricebookEntry", EXTERNAL_ID, c.key(), fields, WriteLane.LIVE,
                ErpOwnedChanges.origin(r, GROUP), claim.correlationId()));
        Map<String, @Nullable String> values = new LinkedHashMap<>();
        values.put("list_price_minor", Long.toString(c.listPrice().minor()));
        values.put("currency", c.listPrice().currency().getCurrencyCode());
        r = ErpOwnedChanges.recordErp(r, GROUP, values, c.occurredAt(), c.version());
        ErpOwnedChanges.save(records, r, existing == null);
        return Outcome.processed("PricebookEntry " + c.key() + " upserted at version " + c.version());
    }

    static BigDecimal unitPrice(ErpPriceChange c) {
        int digits = Math.max(0, c.listPrice().currency().getDefaultFractionDigits());
        return BigDecimal.valueOf(c.listPrice().minor(), digits);
    }
}
