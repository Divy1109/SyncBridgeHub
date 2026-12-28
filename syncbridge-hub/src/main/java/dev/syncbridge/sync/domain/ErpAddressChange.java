package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * MSG-11 {@code CustomerAddressChanged} in canonical form (docs/12 §4.3): the ERP customer's address at
 * {@code version}. {@code causedByCommandId} names the hub command that caused it, if any (the hub's own write).
 */
public record ErpAddressChange(String customerId, @Nullable String externalRef, CanonicalAddress address,
                               long version, Instant occurredAt, @Nullable UUID causedByCommandId) {
}
