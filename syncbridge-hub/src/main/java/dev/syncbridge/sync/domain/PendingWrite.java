package dev.syncbridge.sync.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A value the hub has decided to write to {@code target} and that {@code target} has not confirmed yet. */
public record PendingWrite(Side target, String hash, Map<String, @Nullable String> values) {

    public PendingWrite {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
