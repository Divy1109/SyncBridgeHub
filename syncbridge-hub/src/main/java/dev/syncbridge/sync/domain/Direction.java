package dev.syncbridge.sync.domain;

/** Which way a field group may propagate (ENT-06 {@code direction}). */
public enum Direction {
    BIDIRECTIONAL,
    SF_TO_ERP,
    ERP_TO_SF;

    /** Whether a change made on {@code from} may be written to the other side. */
    public boolean allows(Side from) {
        return switch (this) {
            case BIDIRECTIONAL -> true;
            case SF_TO_ERP -> from == Side.SALESFORCE;
            case ERP_TO_SF -> from == Side.ERP;
        };
    }
}
