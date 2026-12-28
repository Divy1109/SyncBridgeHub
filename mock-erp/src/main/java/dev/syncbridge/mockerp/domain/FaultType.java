package dev.syncbridge.mockerp.domain;

/** ERP-10 fault types (docs/12 §3.2). */
public enum FaultType {
    HTTP_500, HTTP_503, HTTP_429, TIMEOUT, DELAY, DUPLICATE_EVENT, OUT_OF_ORDER_EVENT, COMMIT_THEN_DROP;

    /** Faults that change an HTTP exchange (the rest act on outgoing events). */
    public boolean httpFault() {
        return this != DUPLICATE_EVENT && this != OUT_OF_ORDER_EVENT;
    }
}
