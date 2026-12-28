package dev.syncbridge.sync.domain;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Shipping address in canonical form (docs/12 §2.4): trimmed, empty → null, country ISO 3166-1 alpha-2 upper case.
 */
public record CanonicalAddress(@Nullable String street, @Nullable String city, @Nullable String state,
                               @Nullable String postalCode, @Nullable String country) {

    public CanonicalAddress {
        street = clean(street);
        city = clean(city);
        state = clean(state);
        postalCode = clean(postalCode);
        country = country == null ? null : clean(country.toUpperCase(Locale.ROOT));
    }

    public static CanonicalAddress empty() {
        return new CanonicalAddress(null, null, null, null, null);
    }

    public boolean isEmpty() {
        return street == null && city == null && state == null && postalCode == null && country == null;
    }

    /** The field-group values of ENT-06 {@code account.shipping_address}, keyed as the group's fields. */
    public java.util.Map<String, @Nullable String> toValues() {
        java.util.Map<String, @Nullable String> m = new java.util.TreeMap<>();
        m.put("street", street);
        m.put("city", city);
        m.put("state", state);
        m.put("postal_code", postalCode);
        m.put("country", country);
        return m;
    }

    public static CanonicalAddress fromValues(java.util.Map<String, @Nullable String> v) {
        return new CanonicalAddress(v.get("street"), v.get("city"), v.get("state"), v.get("postal_code"),
                v.get("country"));
    }

    /** What the ERP accepts (ERPAPI-03): street, city and an alpha-2 country are required. */
    public boolean isDeliverable() {
        return street != null && city != null && country != null && countryIsAlpha2();
    }

    /** A country, when present, is two letters (alpha-2). */
    public boolean countryIsAlpha2() {
        return country == null || country.matches("[A-Z]{2}");
    }

    private static @Nullable String clean(@Nullable String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }
}
