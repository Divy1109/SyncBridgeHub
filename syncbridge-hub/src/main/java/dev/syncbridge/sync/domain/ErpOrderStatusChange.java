package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** MSG-10 {@code SalesOrderStatusChanged} in canonical form; {@code externalRef} is the Opportunity ID. */
public record ErpOrderStatusChange(String orderId, String externalRef, OrderStatus status, long version,
                                   Instant occurredAt, @Nullable UUID causedByCommandId) {
}
