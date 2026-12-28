package dev.syncbridge.recon.domain;

/** ENT-16 {@code diff_type} (FR-28). */
public enum DiffType {
    MISSING_IN_ERP, MISSING_IN_SALESFORCE, FIELD_MISMATCH, STATUS_MISMATCH, MISSING_SAGA, STUCK_PENDING,
    ORPHAN_RESERVATION
}
