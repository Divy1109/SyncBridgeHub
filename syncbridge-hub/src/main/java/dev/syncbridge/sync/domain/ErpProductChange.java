package dev.syncbridge.sync.domain;

import java.time.Instant;

/** MSG-12 {@code ProductUpserted} in canonical form. */
public record ErpProductChange(String productId, String sku, String name, boolean active, long version,
                               Instant occurredAt) {
}
