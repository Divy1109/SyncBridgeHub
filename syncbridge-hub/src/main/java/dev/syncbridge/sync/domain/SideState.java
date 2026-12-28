package dev.syncbridge.sync.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One side's last known state of a field group (ENT-05 {@code group_state.<group>.sf|erp}): hash of its values,
 * source time, version, and the values themselves when known (needed to write them back when that side wins). The
 * hash is stored, never recomputed from {@code values}.
 *
 * <p>FC-50: {@code hubWrite} is the hub's last write that this side accepted, with the time it was accepted. A change
 * from this side committed at or before that time was overwritten by it. {@code overwritten} marks such a change: the
 * value a person set, which the side no longer holds (it holds {@code hubWrite}'s value). Both are absent in rows
 * stored before 0.8.26, so {@code overwritten} is nullable: absent means not overwritten.
 */
public record SideState(String hash, @Nullable String sourceTs, @Nullable String version,
                        @Nullable Map<String, @Nullable String> values, @Nullable HubWrite hubWrite,
                        @Nullable Boolean overwritten) {

    /** The hub's write of {@code hash} that the side accepted at {@code at} (ISO instant). */
    public record HubWrite(String hash, String at) {
    }

    public SideState {
        values = values == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public SideState(String hash, @Nullable String sourceTs, @Nullable String version,
                     @Nullable Map<String, @Nullable String> values) {
        this(hash, sourceTs, version, values, null, false);
    }

    public SideState(String hash, @Nullable String sourceTs, @Nullable String version) {
        this(hash, sourceTs, version, null);
    }

    public static SideState of(GroupChange change) {
        return new SideState(change.hash(), change.sourceTs() == null ? null : change.sourceTs().toString(),
                change.sourceVersion(), change.values());
    }

    /** The hash this side holds: the hub's write when that overwrote the change seen last (FC-50). */
    public String heldHash() {
        return isOverwritten() && hubWrite != null ? hubWrite.hash() : hash;
    }

    public boolean isOverwritten() {
        return Boolean.TRUE.equals(overwritten);
    }

    public SideState withHubWrite(HubWrite write) {
        return new SideState(hash, sourceTs, version, values, write, overwritten);
    }

    /** This change, which {@code by} overwrote before the hub saw it (FC-50). */
    public SideState overwrittenBy(HubWrite by) {
        return new SideState(hash, sourceTs, version, values, by, true);
    }
}
