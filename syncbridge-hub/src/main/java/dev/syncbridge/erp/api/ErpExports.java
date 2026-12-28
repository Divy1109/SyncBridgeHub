package dev.syncbridge.erp.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Reads of the ERP export API for reconciliation (docs/12 §3.2 ERPAPI-11 to ERPAPI-16). Items come back flattened,
 * nested objects as dotted keys ({@code shippingAddress.city}, {@code reservation.status}), every value as text.
 * A transport failure or an error answer throws a {@code SyncBridgeException} with an {@code ERP_*} code.
 */
public interface ErpExports {

    enum Kind {
        CUSTOMERS("/customers"), PRODUCTS("/products"), PRICES("/prices"), ORDERS("/orders");

        private final String path;

        Kind(String path) {
            this.path = path;
        }

        public String path() {
            return path;
        }
    }

    record Page(List<Map<String, @Nullable String>> items, @Nullable String nextCursor) {

        public Page {
            items = List.copyOf(items);
        }
    }

    /** One page ({@code modifiedSince} null: everything), at most {@code limit} items (≤ 200). */
    Page page(Kind kind, @Nullable Instant modifiedSince, @Nullable String cursor, int limit);

    /** One item by ID (a price by {@code <productId>:<currency>}); empty on 404. */
    Optional<Map<String, @Nullable String>> one(Kind kind, String id);
}
