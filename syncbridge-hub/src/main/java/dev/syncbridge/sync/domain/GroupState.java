package dev.syncbridge.sync.domain;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * ENT-05 {@code group_state.<group>} (ADR-0012): the agreed base, each side's last known state, and the hub's writes
 * that their targets have not confirmed yet (at most one per side).
 *
 * <p>The base is the last value <em>both</em> sides are known to hold. It moves when the last pending write is
 * confirmed ({@link #confirm}), not when a write is decided: a change on the target side that arrives before the
 * confirmation is then still seen as concurrent (FR-12 AC1).
 */
public record GroupState(@Nullable String baseHash, @Nullable SideState sf, @Nullable SideState erp,
                         @Nullable Map<String, @Nullable String> base, @Nullable Map<Side, PendingWrite> pending,
                         @Nullable InFlightWrite erpInFlight) {

    public GroupState {
        base = base == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(base));
        pending = pending == null || pending.isEmpty() ? Map.of() : Collections.unmodifiableMap(new EnumMap<>(pending));
    }

    public GroupState(@Nullable String baseHash, @Nullable SideState sf, @Nullable SideState erp) {
        this(baseHash, sf, erp, null, null, null);
    }

    public GroupState(@Nullable String baseHash, @Nullable SideState sf, @Nullable SideState erp,
                      @Nullable Map<String, @Nullable String> base, @Nullable Map<Side, PendingWrite> pending) {
        this(baseHash, sf, erp, base, pending, null);
    }

    public static GroupState empty() {
        return new GroupState(null, null, null, null, null, null);
    }

    public GroupState withErpInFlight(@Nullable InFlightWrite w) {
        return new GroupState(baseHash, sf, erp, base, pending, w);
    }

    public @Nullable SideState side(Side s) {
        return s == Side.SALESFORCE ? sf : erp;
    }

    public @Nullable PendingWrite pendingTo(Side s) {
        return pending().get(s);
    }

    @Override
    public Map<Side, PendingWrite> pending() {
        return pending == null ? Map.of() : pending;
    }

    public GroupState withSide(Side s, SideState state) {
        return s == Side.SALESFORCE ? new GroupState(baseHash, state, erp, base, pending, erpInFlight)
                : new GroupState(baseHash, sf, state, base, pending, erpInFlight);
    }

    public GroupState withSf(SideState side) {
        return withSide(Side.SALESFORCE, side);
    }

    public GroupState withPending(PendingWrite write) {
        Map<Side, PendingWrite> p = new EnumMap<>(Side.class);
        p.putAll(pending());
        p.put(write.target(), write);
        return new GroupState(baseHash, sf, erp, base, p, erpInFlight);
    }

    public GroupState withoutPending() {
        return new GroupState(baseHash, sf, erp, base, null, erpInFlight);
    }

    public GroupState withoutPendingTo(Side side) {
        Map<Side, PendingWrite> rest = new EnumMap<>(Side.class);
        rest.putAll(pending());
        rest.remove(side);
        return new GroupState(baseHash, sf, erp, base, rest, erpInFlight);
    }

    public GroupState withBase(String hash, @Nullable Map<String, @Nullable String> values) {
        return new GroupState(hash, sf, erp, values, pending, erpInFlight);
    }

    /**
     * {@code side} now holds the value with {@code hash} (a successful write or its echo). A matching pending write
     * is closed; when no write is pending and both sides hold the same value, that value becomes the base.
     */
    public GroupState confirm(Side side, String hash) {
        SideState before = side(side);
        PendingWrite p = pendingTo(side);
        boolean closes = p != null && p.hash().equals(hash);
        Map<String, @Nullable String> values = closes ? p.values()
                : before != null && before.hash().equals(hash) ? before.values() : null;
        GroupState next = withSide(side, new SideState(hash, before == null ? null : before.sourceTs(),
                before == null ? null : before.version(), values));
        if (closes) {
            Map<Side, PendingWrite> rest = new EnumMap<>(Side.class);
            rest.putAll(pending());
            rest.remove(side);
            next = new GroupState(next.baseHash, next.sf, next.erp, next.base, rest, next.erpInFlight);
        }
        return next.agreed();
    }

    /**
     * The hub's write of {@code hash} was accepted by {@code side} at {@code at} (TX-07): confirms it as
     * {@link #confirm} does and remembers the write, so a change from that side committed before it is recognised as
     * overwritten (FC-50).
     */
    public GroupState confirmHubWrite(Side side, String hash, java.time.Instant at) {
        GroupState next = confirm(side, hash);
        SideState held = java.util.Objects.requireNonNull(next.side(side));
        return next.withSide(side, held.withHubWrite(new SideState.HubWrite(hash, at.toString())));
    }

    /** Moves the base to the common value when nothing is pending and both sides are known to hold it. */
    private GroupState agreed() {
        if (!pending().isEmpty() || sf == null || erp == null || !sf.hash().equals(erp.hash())
                || sf.hash().equals(baseHash)) {
            return this;
        }
        Map<String, @Nullable String> values = sf.values() != null ? sf.values() : erp.values();
        return withBase(sf.hash(), values);
    }
}
