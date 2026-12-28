package dev.syncbridge.sync.application;

import org.jspecify.annotations.Nullable;

/**
 * Salesforce facts the price mapping needs (docs/12 §2.4): the standard Pricebook2 ID that a new PricebookEntry is
 * created in, and whether the org has multiple currencies ({@code CurrencyIsoCode} exists only then).
 */
public record MasterDataSettings(@Nullable String standardPricebookId, boolean multiCurrency) {
}
