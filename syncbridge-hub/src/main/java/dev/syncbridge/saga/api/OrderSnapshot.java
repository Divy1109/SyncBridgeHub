package dev.syncbridge.saga.api;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The validated order a saga runs on (from {@code CanonicalOrder}, docs/12 §2.4): amounts in integer minor units of
 * {@code currency}. Stored in {@code saga_instance.context}, so the saga never re-reads Salesforce.
 */
public record OrderSnapshot(String opportunityId, String sfAccountId, String customerName, Address shippingAddress,
                            String currency, long totalMinor, List<Line> lines, UUID correlationId) {

    public record Address(@Nullable String street, @Nullable String city, @Nullable String state,
                          @Nullable String postalCode, @Nullable String country) {
    }

    public record Line(int lineNo, String sku, String productId, int quantity, long unitPriceMinor,
                       long lineTotalMinor) {
    }

    public OrderSnapshot {
        lines = List.copyOf(lines);
    }
}
