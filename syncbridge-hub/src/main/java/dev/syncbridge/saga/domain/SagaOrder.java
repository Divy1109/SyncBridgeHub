package dev.syncbridge.saga.domain;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The saga's own copy of the order it runs on (from the API's {@code OrderSnapshot}), kept in its context. */
public record SagaOrder(String opportunityId, String sfAccountId, String customerName, Address shippingAddress,
                            String currency, long totalMinor, List<Line> lines, UUID correlationId) {

    public record Address(@Nullable String street, @Nullable String city, @Nullable String state,
                          @Nullable String postalCode, @Nullable String country) {
    }

    public record Line(int lineNo, String sku, String productId, int quantity, long unitPriceMinor,
                       long lineTotalMinor) {
    }

    public SagaOrder {
        lines = List.copyOf(lines);
    }
}
