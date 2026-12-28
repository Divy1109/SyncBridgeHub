package dev.syncbridge.sync.domain;

/** The two systems a field group lives in ({@code field_policy.source_of_truth}, ENT-06). */
public enum Side {
    SALESFORCE,
    ERP;

    public Side other() {
        return this == SALESFORCE ? ERP : SALESFORCE;
    }
}
