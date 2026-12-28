package dev.syncbridge.sync.domain;

/** How a field group's conflict is decided (FR-12, ADR-0012). */
public enum Strategy {
    /** The owner side's value wins. */
    SOURCE_OF_TRUTH,
    /** The later source timestamp wins; changes within the skew tolerance go to review. */
    LAST_WRITER_WINS,
    /** Every conflict goes to the review queue. */
    MANUAL_REVIEW
}
