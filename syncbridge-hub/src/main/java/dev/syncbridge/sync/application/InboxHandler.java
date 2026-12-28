package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;

/**
 * Applies one canonical change inside TX-03 (after the claim row is locked, before the terminal status is set). Locks
 * only rows at lock levels ≥ 4 in ascending order (docs/13 §2.2) and never calls another system (CR-07).
 */
public interface InboxHandler<T> {

    Class<T> type();

    Outcome apply(InboxClaim claim, T change);
}
