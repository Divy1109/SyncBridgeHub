package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxStatus;
import org.jspecify.annotations.Nullable;

/** What applying one inbox event decided: an ordering-terminal status and an operator-readable note. */
public record Outcome(InboxStatus status, @Nullable String note) {

    public static Outcome processed(@Nullable String note) {
        return new Outcome(InboxStatus.PROCESSED, note);
    }
}
