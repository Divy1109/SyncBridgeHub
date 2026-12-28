package dev.syncbridge.mockerp.domain;

/** ERP-06; {@code lineTotalMinor = quantity × unitPriceMinor} (checked by the database). */
public record OrderLine(int lineNo, String productId, String sku, int quantity, long unitPriceMinor,
                        long lineTotalMinor) {
}
