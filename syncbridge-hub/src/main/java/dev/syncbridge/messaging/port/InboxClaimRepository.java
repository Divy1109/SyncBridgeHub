package dev.syncbridge.messaging.port;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** SQL of TX-02, the TX-03 lease check and the failure update on ENT-01. Every time comes from the database. */
public interface InboxClaimRepository {

    List<InboxClaim> claimHeads(Set<InboxStatus> claimable, int max, Duration lease, String workerId);

    boolean lockIfStillClaimed(long id, String workerId);

    boolean finish(long id, String workerId, InboxStatus terminal, @Nullable String note);

    /** Returns the new status and attempt count, empty when the claim is no longer held. */
    Optional<Failed> recordFailure(long id, String workerId, String errorCode, @Nullable String note, boolean quarantine,
                                   int maxAttempts, Duration retryIn);

    boolean retryQuarantined(long id);

    boolean skipQuarantined(long id, String reason);

    record Failed(InboxStatus status, int attempts) {
    }
}
