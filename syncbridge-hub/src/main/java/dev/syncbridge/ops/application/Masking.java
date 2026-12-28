package dev.syncbridge.ops.application;

import dev.syncbridge.ops.domain.OpsRole;
import dev.syncbridge.platform.domain.PiiMaskingPolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Viewer masking of ops-api responses (docs/11 §2.6) with the single {@link PiiMaskingPolicy}: value objects
 * (record groups, conflict sides, message bodies, diff details, audit before/after, payloads) are masked as trees,
 * free text (notes, reasons, error messages, summaries) loses e-mail addresses and phone numbers. Operators and
 * admins see everything.
 */
public final class Masking {

    private static final Set<String> VALUE_KEYS = Set.of("base", "salesforce", "erp", "pending", "body", "details",
            "before", "after", "payload", "fields", "resolvedValues", "customValues", "context", "attributes");
    private static final Set<String> TEXT_KEYS = Set.of("outcomeNote", "failureReason", "errorDetail", "errorMessage",
            "actionReason", "reason", "resolutionReason", "summary", "lastError", "sfErrorMessage");

    private Masking() {
    }

    public static boolean applies(Caller caller) {
        return caller.role() == OpsRole.SB_VIEWER;
    }

    /** The response as the caller may see it. */
    public static @Nullable Object forCaller(Caller caller, @Nullable Object response) {
        return applies(caller) ? mask(null, response) : response;
    }

    private static @Nullable Object mask(@Nullable String key, @Nullable Object node) {
        if (key != null && VALUE_KEYS.contains(key)) {
            return PiiMaskingPolicy.maskTree(plain(node));
        }
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), mask(String.valueOf(k), v)));
            return copy;
        }
        if (node instanceof List<?> list) {
            return list.stream().map(v -> mask(key, v)).toList();
        }
        if (node instanceof String s && key != null && TEXT_KEYS.contains(key)) {
            return PiiMaskingPolicy.maskFreeText(s);
        }
        if (node instanceof Record r) {
            return mask(key, RecordMaps.of(r));
        }
        return node;
    }

    /** Records (timeline entries, pages) as maps, so the tree masking reaches their fields. */
    private static @Nullable Object plain(@Nullable Object node) {
        return node instanceof Record r ? RecordMaps.of(r) : node;
    }
}
