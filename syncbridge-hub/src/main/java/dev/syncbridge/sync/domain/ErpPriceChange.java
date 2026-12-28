package dev.syncbridge.sync.domain;

import dev.syncbridge.platform.domain.Money;
import java.time.Instant;

/** MSG-13 {@code PriceChanged} in canonical form: a list price in integer minor units with its currency. */
public record ErpPriceChange(String productId, Money listPrice, long version, Instant occurredAt) {

    /** ERP key and {@code SB_ERP_Price_Key__c} value: {@code <productId>:<currency>}. */
    public String key() {
        return productId + ":" + listPrice.currency().getCurrencyCode();
    }
}
