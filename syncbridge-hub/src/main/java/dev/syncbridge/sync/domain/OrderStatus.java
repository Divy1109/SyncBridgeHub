package dev.syncbridge.sync.domain;

import org.jspecify.annotations.Nullable;

/**
 * ERP sales-order status (BR-10): it only moves forward, CREATED < CONFIRMED < PICKING < SHIPPED < DELIVERED, and
 * CANCELLED is terminal (reachable from any status before DELIVERED).
 */
public enum OrderStatus {
    CREATED, CONFIRMED, PICKING, SHIPPED, DELIVERED, CANCELLED;

    /** Whether this status may follow {@code previous} (null: nothing known yet). */
    public boolean canFollow(@Nullable OrderStatus previous) {
        if (previous == null) {
            return true;
        }
        if (previous == CANCELLED || previous == DELIVERED) {
            return false;
        }
        return this == CANCELLED || ordinal() > previous.ordinal();
    }

    public static @Nullable OrderStatus parse(@Nullable String s) {
        if (s == null) {
            return null;
        }
        for (OrderStatus v : values()) {
            if (v.name().equals(s)) {
                return v;
            }
        }
        return null;
    }
}
