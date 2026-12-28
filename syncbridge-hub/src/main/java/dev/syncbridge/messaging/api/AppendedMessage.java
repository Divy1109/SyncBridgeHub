package dev.syncbridge.messaging.api;

import java.util.UUID;

/** The stored outbox row: {@code id} orders the group and is the SQS deduplication ID; {@code commandId} is the
 * {@code Idempotency-Key} the ERP adapter uses. */
public record AppendedMessage(long id, UUID messageId, UUID commandId) {
}
