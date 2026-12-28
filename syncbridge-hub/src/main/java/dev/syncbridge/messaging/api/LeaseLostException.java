package dev.syncbridge.messaging.api;

/**
 * The claim is no longer this worker's: its lease expired and another worker re-claimed the row, or the row already
 * has a terminal status (FC-25). The caller rolls back and drops the claim; nothing is recorded as a failure.
 */
public class LeaseLostException extends RuntimeException {

    public LeaseLostException(InboxClaim claim) {
        super("lease on inbox event " + claim.id() + " is no longer held by " + claim.claimedBy());
    }
}
