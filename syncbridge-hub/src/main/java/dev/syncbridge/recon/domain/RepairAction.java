package dev.syncbridge.recon.domain;

/** ENT-16 {@code repair_action}: what would fix a diff (FR-30). */
public enum RepairAction {
    WRITE_TO_SALESFORCE, SEND_TO_ERP, START_SAGA, RELEASE_RESERVATION, NONE
}
