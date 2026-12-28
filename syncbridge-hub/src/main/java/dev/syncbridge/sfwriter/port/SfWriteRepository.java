package dev.syncbridge.sfwriter.port;

import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-08 access. Every state change after a claim is guarded by {@code status = 'IN_FLIGHT' AND batch_id}. */
public interface SfWriteRepository {

    /** {@code externalIdField} is set for an upsert; a claimed batch never mixes updates and upserts. */
    record ClaimedWrite(long id, String sobject, String recordKey, Map<String, @Nullable Object> fields,
                        WriteLane lane, List<WriteOrigin> origins, UUID correlationId, int attempts,
                        @Nullable String externalIdField) {
    }

    long upsertPending(SfWriteRequest request);

    /** Deletes the {@code PENDING} request of the record if its only origin has {@code ref}. */
    /** A {@code PENDING} or {@code IN_FLIGHT} request exists for the record. */
    boolean hasOpen(String sobject, String recordKey);

    boolean withdrawPending(String sobject, String recordKey, String ref);

    /** Returns requests whose lease ran out to {@code PENDING}, merging each into a newer pending request if any. */
    int recoverExpired();

    /** Claims up to {@code max} due requests of the sObject and lane with the oldest due request (WF-08 steps 1–2). */
    /** Claims due requests of one sObject and one of {@code lanes} (LIVE first); empty {@code lanes} claims nothing. */
    List<ClaimedWrite> claim(UUID batchId, String worker, int max, Duration lease, Set<WriteLane> lanes);

    boolean succeeded(long id, UUID batchId);

    boolean retry(long id, UUID batchId, String errorCode, @Nullable String message, Duration delay);

    /** Back to {@code PENDING} after {@code delay} without counting an attempt (the call was never made). */
    boolean defer(long id, UUID batchId, String errorCode, Duration delay);

    boolean failed(long id, UUID batchId, String errorCode, @Nullable String message);
}
