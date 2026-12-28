package dev.syncbridge.messaging.api;

/**
 * Writes outbox rows in the caller's business transaction ({@code MANDATORY}): the message is sent if and only if the
 * state change commits (brief §2.6, ADR-0002). Bodies over 64 KB are refused ({@code PAYLOAD_TOO_LARGE}).
 */
public interface OutboxAppender {

    AppendedMessage append(OutboxMessage message);
}
