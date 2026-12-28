package dev.syncbridge.ingest.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-04: one backfill of an entity over a commit-time window (WF-09, FR-04). */
public record BackfillRun(UUID id, Trigger trigger, String entity, Instant windowStart, Instant windowEnd,
                          @Nullable Method method, @Nullable String bulkJobId, @Nullable String nextCursor,
                          Status status, int recordsFound, int recordsEnqueued, int apiCallsUsed, String requestedBy,
                          @Nullable String reason, @Nullable String errorCode, UUID correlationId) {

    public enum Trigger { GAP_EVENT, INVALID_REPLAY_ID, OPERATOR, RECONCILIATION }

    public enum Method { REST_QUERY, BULK_API_2 }

    public enum Status { PENDING, RUNNING, COMPLETED, FAILED, CANCELLED }
}
