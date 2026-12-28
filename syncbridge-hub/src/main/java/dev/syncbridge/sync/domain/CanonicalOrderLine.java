package dev.syncbridge.sync.domain;

/** One order line; {@code lineTotalMinor = quantity × unitPriceMinor} in integer arithmetic (BR-03). */
public record CanonicalOrderLine(int lineNo, String sku, String productId, int quantity, long unitPriceMinor,
                                 long lineTotalMinor) {
}
