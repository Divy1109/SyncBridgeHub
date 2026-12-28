package dev.syncbridge.platform.domain;

import java.util.Arrays;

/** Flows an operator can pause (ENT-17, WF-13). */
public enum FlowId {
    INBOX_PROCESSING("inbox-processing"),
    ORDER_SAGA("order-saga"),
    ERP_DISPATCH("erp-dispatch"),
    ERP_EVENT_INTAKE("erp-event-intake"),
    SF_WRITE("sf-write"),
    RECONCILIATION_REPAIR("reconciliation-repair"),
    BACKFILL("backfill");

    private final String id;

    FlowId(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static FlowId fromId(String id) {
        return Arrays.stream(values()).filter(f -> f.id.equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown flow " + id));
    }
}
