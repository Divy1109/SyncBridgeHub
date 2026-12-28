package dev.syncbridge.sync.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * SHA-256 of one field group's canonical values (ADR-0012, docs/12 §2.5): fields sorted by name, each written as
 * {@code name=value} with a unit separator, null written as a distinct marker. Equal values give equal hashes on both
 * sides of the integration, which is what echo suppression and change detection compare.
 */
public final class GroupHash {

    private GroupHash() {
    }

    public static String of(Map<String, @Nullable String> values) {
        SortedMap<String, @Nullable String> sorted = new TreeMap<>(values);
        StringBuilder b = new StringBuilder();
        sorted.forEach((k, v) -> b.append(k).append('=').append(v == null ? "\u0000" : v).append('\u001f'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String ofName(@Nullable String name) {
        return of(java.util.Collections.singletonMap("name", name));
    }

    public static String ofAddress(CanonicalAddress a) {
        return of(a.toValues());
    }
}
