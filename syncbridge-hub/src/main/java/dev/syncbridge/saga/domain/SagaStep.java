package dev.syncbridge.saga.domain;

/** Steps S1–S5 and compensations C3, C2, C0 (docs/13 §4.1 step table). */
public enum SagaStep {
    ENSURE_CUSTOMER(false, false),
    CREATE_ORDER(false, false),
    RESERVE_STOCK(false, false),
    /** The pivot: after its success nothing is compensated. */
    CONFIRM_ORDER(false, false),
    WRITE_BACK(false, true),
    RELEASE_STOCK(true, false),
    CANCEL_ORDER(true, false),
    WRITE_BACK_FAILURE(true, true);

    private final boolean compensation;
    private final boolean salesforceWrite;

    SagaStep(boolean compensation, boolean salesforceWrite) {
        this.compensation = compensation;
        this.salesforceWrite = salesforceWrite;
    }

    public boolean isCompensation() {
        return compensation;
    }

    /** Carried out by a Salesforce write request rather than an ERP command. */
    public boolean isSalesforceWrite() {
        return salesforceWrite;
    }
}
