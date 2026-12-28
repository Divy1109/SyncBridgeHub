package dev.syncbridge.erp.api;

import dev.syncbridge.platform.domain.ErrorCode;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Result of one ERP command execution (docs/12 §3.4), handed to the owning listener in TX-05.
 *
 * @param result      values the ERP returned that the owner needs ({@code orderId}, {@code reservationId},
 *                    {@code customerId}, {@code version}); empty unless {@link Status#SUCCEEDED} or a version mismatch
 * @param detail      masked, human-readable reason for a failure (shown to operators and, for business rejections,
 *                    written to Salesforce)
 * @param attempt     SQS {@code ApproximateReceiveCount} of the delivery that produced this outcome
 */
public record CommandOutcome(UUID commandId, ErpCommandType type, Status status, @Nullable ErrorCode code,
                             Map<String, String> result, @Nullable String detail, @Nullable UUID correlationId,
                             @Nullable String causationRef, @Nullable UUID replayOf, String aggregateId, int attempt) {

    public enum Status {
        /** The ERP holds the effect (including an idempotent repeat and {@code order-exists} with {@code matches}). */
        SUCCEEDED,
        /** A valid business answer that will not change on retry ({@code out-of-stock}, {@code invalid-state}, 412). */
        BUSINESS_REJECTED,
        /** Bad request, unknown entity or mismatching duplicate: the command goes to the DLQ. */
        FAILED_PERMANENT,
        /** Timeout, connection error, 5xx or 429: SQS redelivers after a back-off; reported for the step log. */
        FAILED_RETRYABLE
    }

    public CommandOutcome {
        result = Map.copyOf(result);
    }
}
