package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.AbstractOutboxIT;
import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.IllegalTransactionStateException;

/** ADR-0002: outbox rows exist only with their business transaction; envelope per docs/12 §4.2. */
class OutboxAppenderIT extends AbstractOutboxIT {

    @Test
    void appendOutsideABusinessTransactionIsRefused() { // INV: no dual write
        assertThatThrownBy(() -> appender.append(OutboxMessage.command("EnsureCustomer", "order:006J000000NwTrAIAV",
                "order", "006J000000NwTrAIAV", "{}", UUID.randomUUID(), null)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void rolledBackTransactionLeavesNoMessage() { // ADR-0002
        tx.executeWithoutResult(s -> {
            append("order:006J000000NwTrAIAV", "EnsureCustomer", 1);
            s.setRollbackOnly();
        });

        assertThat(jdbc.sql("SELECT count(*) FROM messaging.outbox_event").query(Long.class).single()).isZero();
    }

    @Test
    void envelopeCarriesIdsTypeAggregateAndPayload() { // docs/12 §4.2
        AppendedMessage m = append("order:006J000000NwTrAIAV", "CreateSalesOrder", 7);

        assertThat(m.commandId()).isEqualTo(m.messageId());
        Map<String, Object> row = jdbc.sql("""
                SELECT payload ->> 'messageId' AS mid, payload ->> 'commandId' AS cid, payload ->> 'type' AS type,
                       payload ->> 'schemaVersion' AS v, payload ->> 'occurredAt' AS at,
                       payload -> 'aggregate' ->> 'id' AS agg, payload -> 'payload' ->> 'seq' AS seq,
                       payload ->> 'causationRef' AS cause, message_group_id
                  FROM messaging.outbox_event WHERE id = :id""").param("id", m.id()).query().singleRow();
        assertThat(row).containsEntry("mid", m.messageId().toString()).containsEntry("cid", m.commandId().toString())
                .containsEntry("type", "CreateSalesOrder").containsEntry("v", "1")
                .containsEntry("at", "2026-12-12T09:41:00Z").containsEntry("agg", "006J000000NwTrAIAV")
                .containsEntry("seq", "7").containsEntry("cause", "test:order:006J000000NwTrAIAV:7")
                .containsEntry("message_group_id", "order:006J000000NwTrAIAV");
    }

    @Test
    void replayKeepsTheOriginalCommandId() { // ADR-0002: DLQ replays reuse command_id
        UUID original = UUID.fromString("0193b8e2-7d11-7000-8000-0000000000c2");
        AppendedMessage m = tx.execute(s -> appender.append(new OutboxMessage(
                dev.syncbridge.messaging.api.Destination.ERP_COMMANDS, "CreateSalesOrder", "order:006J000000NwTrAIAV",
                "order", "006J000000NwTrAIAV", "{}", UUID.randomUUID(), null, original, original)));

        assertThat(m.commandId()).isEqualTo(original);
        assertThat(m.messageId()).isNotEqualTo(original);
    }

    @Test
    void bodyOverSixtyFourKilobytesIsRefused() { // docs/12 §4.2
        String big = "{\"blob\":\"" + "x".repeat(70 * 1024) + "\"}";
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> appender.append(OutboxMessage.command("CreateSalesOrder",
                "order:006J000000NwTrAIAV", "order", "006J000000NwTrAIAV", big, UUID.randomUUID(), null))))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYLOAD_TOO_LARGE));
    }
}
