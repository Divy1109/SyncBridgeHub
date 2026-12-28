package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.FailureKind;
import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.LeaseLostException;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.messaging.port.InboxClaimRepository;
import dev.syncbridge.platform.domain.ErrorClass;
import dev.syncbridge.platform.domain.ErrorCode;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * ENT-01 phase 2 (ADR-0007). Retry schedule and attempt limit come from docs/13 §3.3: back-off 10 s, 1 min, 5 min,
 * 30 min, 2 h; after 5 attempts {@code QUARANTINED}. {@code PERMANENT} and {@code POISON} failures quarantine at once.
 */
public class DefaultInboxClaimer implements InboxClaimer {

    private static final Set<InboxStatus> TERMINAL = EnumSet.of(InboxStatus.PROCESSED, InboxStatus.STALE,
            InboxStatus.ECHO, InboxStatus.DUPLICATE_BUSINESS_KEY, InboxStatus.SKIPPED);
    private final InboxClaimRepository inbox;
    private final MessageFailureRecorder failures;
    private final List<Duration> retryDelays;
    private final int maxAttempts;

    public DefaultInboxClaimer(InboxClaimRepository inbox, MessageFailureRecorder failures, List<Duration> retryDelays,
                               int maxAttempts) {
        if (retryDelays.isEmpty() || maxAttempts < 1) {
            throw new IllegalArgumentException("retry delays and a positive attempt limit are required");
        }
        this.inbox = inbox;
        this.failures = failures;
        this.retryDelays = List.copyOf(retryDelays);
        this.maxAttempts = maxAttempts;
    }

    @Override
    @Transactional
    public List<InboxClaim> claimHeads(Set<InboxStatus> claimable, int max, Duration lease, String workerId) {
        if (!EnumSet.of(InboxStatus.RECEIVED, InboxStatus.NEEDS_FETCH).containsAll(claimable)) {
            throw new IllegalArgumentException("only RECEIVED and NEEDS_FETCH rows are claimable: " + claimable);
        }
        return inbox.claimHeads(claimable, max, lease, workerId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForApply(InboxClaim claim) {
        if (!inbox.lockIfStillClaimed(claim.id(), claim.claimedBy())) {
            throw new LeaseLostException(claim);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(InboxClaim claim, InboxStatus terminal, @Nullable String note) {
        if (!TERMINAL.contains(terminal)) {
            throw new IllegalArgumentException(terminal + " is not an ordering-terminal status");
        }
        if (!inbox.finish(claim.id(), claim.claimedBy(), terminal, cut(note))) {
            throw new LeaseLostException(claim);
        }
    }

    @Override
    @Transactional
    public InboxStatus fail(InboxClaim claim, ErrorCode code, String message, @Nullable String exceptionType) {
        int attempt = claim.attempts() + 1;
        failures.record(FailureKind.INBOX_EVENT, Long.toString(claim.id()), attempt, code, message, exceptionType,
                claim.correlationId());
        ErrorClass c = DefaultMessageFailureRecorder.storedClass(code.errorClass());
        boolean quarantine = c != ErrorClass.RETRYABLE;
        Duration retryIn = retryDelays.get(Math.min(attempt, retryDelays.size()) - 1);
        return inbox.recordFailure(claim.id(), claim.claimedBy(), code.name(),
                        cut(DefaultMessageFailureRecorder.mask(message)), quarantine, maxAttempts, retryIn)
                .map(InboxClaimRepository.Failed::status)
                .orElseThrow(() -> new LeaseLostException(claim));
    }

    @Override
    @Transactional
    public boolean retryQuarantined(long id) {
        return inbox.retryQuarantined(id);
    }

    @Override
    @Transactional
    public boolean skipQuarantined(long id, String reason) {
        return inbox.skipQuarantined(id, cut(reason));
    }

    private static @Nullable String cut(@Nullable String note) {
        return note == null || note.length() <= 500 ? note : note.substring(0, 499) + "…";
    }
}
