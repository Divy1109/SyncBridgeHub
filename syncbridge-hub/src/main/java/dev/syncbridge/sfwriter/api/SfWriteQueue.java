package dev.syncbridge.sfwriter.api;

/**
 * Queues a write in the caller's transaction ({@code MANDATORY}): it becomes visible to the writer only if the business
 * change commits. A pending request for the same record absorbs it (FR-27): fields merged, newer value wins per field,
 * origins appended, higher-priority lane kept.
 *
 * @return the ENT-08 row ID that will carry the write
 */
public interface SfWriteQueue {

    long enqueue(SfWriteRequest request);

    /**
     * Withdraws the pending request for one record when {@code originRef} is its only requester and no writer has
     * claimed it yet ({@code MANDATORY}, lock level 9), e.g. when a conflict opens on a value the request carries.
     *
     * @return true if a request was removed; false if there is none, it is in flight or written, or it also carries
     *     another requester's fields
     */
    boolean withdraw(String sobject, String recordKey, String originRef);

    /** True while a request for the record is {@code PENDING} or {@code IN_FLIGHT} (no transaction needed). */
    boolean pending(String sobject, String recordKey);
}
