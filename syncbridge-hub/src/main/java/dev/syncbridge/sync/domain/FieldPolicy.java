package dev.syncbridge.sync.domain;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** ENT-06: the policy of one field group (ADR-0012). Policies are data; the resolver reads them, never code. */
public record FieldPolicy(String entity, String fieldGroup, List<String> fields, Strategy strategy,
                          @Nullable Side sourceOfTruth, Direction direction, Duration skewTolerance, boolean enabled,
                          long version) {

    public static final Duration MAX_SKEW_TOLERANCE = Duration.ofSeconds(60);

    public FieldPolicy {
        fields = List.copyOf(fields);
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("a field group needs at least one field");
        }
        if (strategy == Strategy.SOURCE_OF_TRUTH && sourceOfTruth == null) {
            throw new IllegalArgumentException("SOURCE_OF_TRUTH needs a source of truth");
        }
        if (skewTolerance.isNegative() || skewTolerance.compareTo(MAX_SKEW_TOLERANCE) > 0) {
            throw new IllegalArgumentException("skew tolerance must be between 0 and 60 s");
        }
    }
}
