package dev.syncbridge.sync.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The one ERP address command (MSG-07) the hub has sent and not yet seen the outcome of. Only one is in flight per
 * record: its success moves the ERP version, so a second command sent meanwhile would fail {@code If-Match} on the
 * hub's own write. A newer value waits as the pending write and is sent when this one's outcome arrives.
 */
public record InFlightWrite(UUID commandId, String hash, Map<String, @Nullable String> values, long expectedVersion) {

    public InFlightWrite {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
