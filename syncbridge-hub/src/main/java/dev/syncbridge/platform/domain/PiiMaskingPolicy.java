package dev.syncbridge.platform.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The single masking policy for viewers and logs (docs/11 §2.6, FR-31, NFR-11): address lines become
 * {@code ••• <last 2 chars>}, postal codes {@code •••}, emails and phone numbers are removed, and every other string
 * leaf of a payload is masked. Works on plain maps and lists so the domain stays framework-free.
 */
public final class PiiMaskingPolicy {

    public static final String MASK = "•••";
    private static final Set<String> REMOVED_KEYS = Set.of("email", "phone", "mobilephone");
    private static final Set<String> POSTAL_KEYS = Set.of("postalcode", "postal_code", "shippingpostalcode");
    /** Identifiers and vocabulary values stay readable: they are needed to operate and contain no personal data. */
    private static final Set<String> KEPT_KEYS = Set.of("id", "type", "status", "entity", "currency", "country",
            "sku", "externalref", "correlationid", "commandid", "eventid", "messageid", "schemaversion",
            "productid", "erpproductid", "productcode", "customerid", "orderid", "reservationid", "lineno");

    private static final java.util.regex.Pattern EMAIL =
            java.util.regex.Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final java.util.regex.Pattern PHONE =
            java.util.regex.Pattern.compile("\\+?\\d[\\d ()-]{6,}\\d");

    private PiiMaskingPolicy() {
    }

    /** Free text such as error messages: e-mail addresses and phone-shaped numbers (a leading {@code +} or separators, ≥ 8 digits) become {@link #MASK}. */
    public static String maskFreeText(String text) {
        String noEmail = EMAIL.matcher(text).replaceAll(MASK);
        return PHONE.matcher(noEmail).replaceAll(m -> {
            String g = m.group();
            boolean phoneShaped = (g.startsWith("+") || g.chars().anyMatch(c -> c == ' ' || c == '-' || c == '('))
                    && !g.matches("\\d{4}-\\d{2}-\\d{2}.*"); // ISO dates stay
            return phoneShaped && g.replaceAll("\\D", "").length() >= 8 ? MASK
                    : java.util.regex.Matcher.quoteReplacement(g);
        });
    }

    public static String maskAddressLine(String value) {
        if (value.length() <= 2) {
            return MASK;
        }
        return MASK + " " + value.substring(value.length() - 2);
    }

    /** Returns a masked deep copy of a JSON-like structure (maps, lists, strings, numbers, booleans, nulls). */
    public static @Nullable Object maskTree(@Nullable Object node) {
        return maskTree(null, node);
    }

    private static @Nullable Object maskTree(@Nullable String key, @Nullable Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                String name = String.valueOf(k);
                if (!REMOVED_KEYS.contains(name.toLowerCase())) {
                    copy.put(name, maskTree(name, v));
                }
            });
            return copy;
        }
        if (node instanceof List<?> list) {
            return list.stream().map(v -> maskTree(key, v)).toList();
        }
        if (node instanceof String s) {
            String k = key == null ? "" : key.toLowerCase();
            if (KEPT_KEYS.contains(k) || k.endsWith("id") || k.endsWith("_id")) {
                return s;
            }
            if (POSTAL_KEYS.contains(k)) {
                return MASK;
            }
            return maskAddressLine(s);
        }
        return node;
    }
}
