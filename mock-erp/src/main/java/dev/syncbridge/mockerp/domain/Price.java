package dev.syncbridge.mockerp.domain;

/** ERP-03 list price of one product in one currency, in minor units. */
public record Price(String productId, String currency, long listPriceMinor, long version) {
}
