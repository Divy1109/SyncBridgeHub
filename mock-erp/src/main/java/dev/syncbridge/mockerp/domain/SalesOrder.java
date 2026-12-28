package dev.syncbridge.mockerp.domain;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** ERP-05 with its lines (ERP-06) and reservation (ERP-07). Status only moves forward (BR-10). */
public record SalesOrder(String id, String externalRef, String customerId, String status, String currency,
                         long totalMinor, Address shippingAddress, long version, List<OrderLine> lines,
                         @Nullable Reservation reservation) {

    public static final List<String> FORWARD = List.of("CREATED", "CONFIRMED", "PICKING", "SHIPPED", "DELIVERED");
    static final Map<String, Integer> RANK = Map.of("CREATED", 0, "CONFIRMED", 1, "PICKING", 2, "SHIPPED", 3,
            "DELIVERED", 4, "CANCELLED", 5);

    public SalesOrder withReservation(@Nullable Reservation r) {
        return new SalesOrder(id, externalRef, customerId, status, currency, totalMinor, shippingAddress, version,
                lines, r);
    }

    public boolean isConfirmedOrLater() {
        int rank = RANK.get(status);
        return rank >= 1 && rank <= 4;
    }
}
