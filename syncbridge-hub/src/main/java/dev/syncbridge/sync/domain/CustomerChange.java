package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * An Account change from Salesforce in canonical form: only the field groups present in the event are set
 * ({@code name}, {@code shipping_address}; docs/12 §2.4).
 *
 * <p>{@code addressFields} names the address keys ({@link CanonicalAddress#toValues}) an UPDATE event carries: CDC
 * sends only the changed parts of a compound field, the others are null (FC-47). {@code null} means the event carries
 * the whole address (CREATE, snapshot, fetch).
 */
public record CustomerChange(String sfAccountId, String changeType, @Nullable String name,
                             @Nullable CanonicalAddress shippingAddress, Set<String> changedGroups,
                             @Nullable Instant sourceTimestamp, @Nullable String commitUser,
                             @Nullable String changeOrigin, @Nullable Set<String> addressFields) {

    public static final String GROUP_NAME = "name";
    public static final String GROUP_SHIPPING_ADDRESS = "shipping_address";

    public CustomerChange {
        changedGroups = Set.copyOf(changedGroups);
        addressFields = addressFields == null ? null : Set.copyOf(addressFields);
    }

    public CustomerChange(String sfAccountId, String changeType, @Nullable String name,
                          @Nullable CanonicalAddress shippingAddress, Set<String> changedGroups,
                          @Nullable Instant sourceTimestamp, @Nullable String commitUser,
                          @Nullable String changeOrigin) {
        this(sfAccountId, changeType, name, shippingAddress, changedGroups, sourceTimestamp, commitUser, changeOrigin,
                null);
    }

    /** The whole address, completed from what the hub last knew of the parts the event did not carry. */
    public CustomerChange withWholeAddress(CanonicalAddress whole) {
        return new CustomerChange(sfAccountId, changeType, name, whole, changedGroups, sourceTimestamp, commitUser,
                changeOrigin, null);
    }

    public CustomerChange withoutGroup(String group) {
        Set<String> groups = new HashSet<>(changedGroups);
        groups.remove(group);
        return new CustomerChange(sfAccountId, changeType, name, shippingAddress, groups, sourceTimestamp, commitUser,
                changeOrigin, addressFields);
    }
}
