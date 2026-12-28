package dev.syncbridge.sfwriter.api;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Who asked for a write (ENT-08 {@code origins}, stored as {@code {kind, ref, notify}}): {@code ref} is the requester's
 * own reference (e.g. {@code saga:<id>:WRITE_BACK}); with {@code wantsOutcome} the requester's
 * {@code SfWriteOutcomeListener} is told the outcome.
 */
public record WriteOrigin(Kind kind, String ref, @JsonProperty("notify") boolean wantsOutcome) {

    public enum Kind {
        SAGA, SYNC, RECON, OPERATOR
    }
}
