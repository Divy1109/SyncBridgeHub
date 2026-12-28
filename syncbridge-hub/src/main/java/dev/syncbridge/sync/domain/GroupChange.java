package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A new value of one field group seen on {@code from}, with its source time (CDC commit time or ERP updatedAt). */
public record GroupChange(Side from, Map<String, @Nullable String> values, String hash, @Nullable Instant sourceTs,
                          @Nullable String sourceVersion) {

    public GroupChange {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static GroupChange of(Side from, Map<String, @Nullable String> values, @Nullable Instant sourceTs,
                                 @Nullable String sourceVersion) {
        return new GroupChange(from, values, GroupHash.of(values), sourceTs, sourceVersion);
    }
}
