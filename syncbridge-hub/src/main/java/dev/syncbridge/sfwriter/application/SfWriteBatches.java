package dev.syncbridge.sfwriter.application;

import dev.syncbridge.platform.domain.PiiMaskingPolicy;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway.RecordResult;
import dev.syncbridge.sfwriter.port.SfWriteOutcomeListener;
import dev.syncbridge.sfwriter.port.SfWriteRepository;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sfwriter.port.SfWriteRepository.ClaimedWrite;
import dev.syncbridge.sfwriter.port.SfWrittenValuesListener;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * The writer's transactions: claim a batch (lease expiry recovery first), and TX-07, which records every record's
 * result, tells the origins with {@code notify} and the written-values observers, all in one commit.
 */
public class SfWriteBatches {

    /** Per-record Salesforce errors that may succeed later (docs/12 §2.6); {@code DUPLICATE_VALUE} only once. */
    static final Set<String> RETRYABLE = Set.of("UNABLE_TO_LOCK_ROW");
    static final String RETRY_ONCE = "DUPLICATE_VALUE";

    private static final Logger log = LoggerFactory.getLogger(SfWriteBatches.class);
    private final SfWriteRepository writes;
    private final Map<WriteOrigin.Kind, SfWriteOutcomeListener> byOrigin = new EnumMap<>(WriteOrigin.Kind.class);
    private final List<SfWrittenValuesListener> observers;
    private final WriterSettings settings;

    public SfWriteBatches(SfWriteRepository writes, List<SfWriteOutcomeListener> listeners,
                          List<SfWrittenValuesListener> observers, WriterSettings settings) {
        this.writes = writes;
        for (SfWriteOutcomeListener l : listeners) {
            for (WriteOrigin.Kind k : l.origins()) {
                if (byOrigin.put(k, l) != null) {
                    throw new IllegalStateException("Two SfWriteOutcomeListeners handle origin " + k);
                }
            }
        }
        this.observers = List.copyOf(observers);
        this.settings = settings;
    }

    @Transactional
    public List<ClaimedWrite> claim(UUID batchId, String worker, Set<WriteLane> lanes) {
        int recovered = writes.recoverExpired();
        if (recovered > 0) {
            log.warn("{} Salesforce write request(s) had an expired lease and were queued again", recovered);
        }
        return writes.claim(batchId, worker, settings.batchMax(), settings.lease(), lanes);
    }

    /** TX-07 after a Composite call: one result per claimed request, in the same order. */
    @Transactional
    public Counts complete(UUID batchId, List<ClaimedWrite> batch, List<RecordResult> results) {
        if (results.size() != batch.size()) {
            throw new IllegalStateException("Composite returned " + results.size() + " results for " + batch.size()
                    + " records");
        }
        Counts counts = new Counts();
        List<Runnable> observations = new ArrayList<>();
        List<Runnable> notifications = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) { // level 9 first: the batch's own rows (docs/13 §2.3, WF-08)
            ClaimedWrite w = batch.get(i);
            RecordResult r = results.get(i);
            if (r.success()) {
                if (writes.succeeded(w.id(), batchId)) {
                    counts.succeeded++;
                    observations.add(() -> observers.forEach(o -> o.onWritten(w.sobject(), w.recordKey(),
                            w.fields())));
                    notifications.add(() -> notifyOrigins(w, SfWriteOutcome.Status.SUCCEEDED, null, null));
                }
            } else {
                recordFailure(batchId, w, r.errorCode() == null ? "UNKNOWN" : r.errorCode(), r.message(),
                        retryable(r.errorCode(), w.attempts()), counts, notifications);
            }
        }
        observations.forEach(Runnable::run);   // then sync_record (level 4)
        notifications.forEach(Runnable::run);  // then the origins (saga level 6 and up)
        return counts;
    }

    /** The whole call failed: retryable codes go back to {@code PENDING} with back-off, others end {@code FAILED}. */
    @Transactional
    public Counts failBatch(UUID batchId, List<ClaimedWrite> batch, String errorCode, @Nullable String message,
                            boolean retryable) {
        Counts counts = new Counts();
        List<Runnable> notifications = new ArrayList<>();
        batch.forEach(w -> recordFailure(batchId, w, errorCode, message, retryable, counts, notifications));
        notifications.forEach(Runnable::run);
        return counts;
    }

    /** The governor refused the call before it was made: back to {@code PENDING}, no attempt counted. */
    @Transactional
    public int deferBatch(UUID batchId, List<ClaimedWrite> batch, String errorCode) {
        int n = 0;
        for (ClaimedWrite w : batch) {
            if (writes.defer(w.id(), batchId, errorCode, settings.retryInitial())) {
                n++;
            }
        }
        return n;
    }

    private void recordFailure(UUID batchId, ClaimedWrite w, String code, @Nullable String message, boolean retryable,
                               Counts counts, List<Runnable> notifications) {
        String masked = message == null ? null : cut(PiiMaskingPolicy.maskFreeText(message));
        if (retryable && w.attempts() + 1 < settings.maxAttempts()) {
            if (writes.retry(w.id(), batchId, code, masked, settings.retryDelay(w.attempts()))) {
                counts.retried++;
            }
        } else if (writes.failed(w.id(), batchId, code, masked)) {
            counts.failed++;
            notifications.add(() -> notifyOrigins(w, SfWriteOutcome.Status.FAILED, code, masked));
        }
    }

    private void notifyOrigins(ClaimedWrite w, SfWriteOutcome.Status status, @Nullable String code,
                               @Nullable String message) {
        for (WriteOrigin origin : w.origins()) {
            if (!origin.wantsOutcome()) {
                continue;
            }
            SfWriteOutcomeListener listener = byOrigin.get(origin.kind());
            if (listener == null) {
                log.warn("no SfWriteOutcomeListener for origin {} of write {}", origin.kind(), w.id());
                continue;
            }
            listener.onWriteOutcome(new SfWriteOutcome(w.id(), w.sobject(), w.recordKey(), w.fields(), origin, status,
                    code, message, w.correlationId()));
        }
    }

    static boolean retryable(@Nullable String code, int attemptsSoFar) {
        return code != null && (RETRYABLE.contains(code) || (RETRY_ONCE.equals(code) && attemptsSoFar == 0));
    }

    private static String cut(String s) {
        return s.length() <= 2000 ? s : s.substring(0, 2000);
    }

    /** What one batch ended as. */
    public static final class Counts {
        public int succeeded;
        public int retried;
        public int failed;
    }
}
