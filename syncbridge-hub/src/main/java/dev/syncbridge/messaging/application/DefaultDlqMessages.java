package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.api.DlqMessages;
import dev.syncbridge.messaging.api.DlqReplayTracker;
import dev.syncbridge.messaging.api.OutboxAppender;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.messaging.port.DlqRepository;
import dev.syncbridge.messaging.port.DlqRepository.DlqRow;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * API-17/API-18 and the replay close-out of WF-12 (lock order: DLQ row 3 → outbox 10 → audit 12). A command replay
 * keeps the original {@code commandId} (the ERP answers from its idempotency record if it already acted, FC-29) and
 * carries {@code replayOf = <dlq id>}; it joins the original message group.
 */
@Service
public class DefaultDlqMessages implements DlqMessages, DlqReplayTracker {

    static final String COMMANDS_DLQ = "syncbridge-erp-commands-dlq.fifo";
    private final DlqRepository dlq;
    private final OutboxAppender outbox;
    private final AuditLog audit;
    private final JsonMapper json;
    private final MeterRegistry meters;

    public DefaultDlqMessages(DlqRepository dlq, OutboxAppender outbox, AuditLog audit, JsonMapper json,
                              MeterRegistry meters) {
        this.dlq = dlq;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
        this.meters = meters;
    }

    @Override
    @Transactional
    public Replay replay(UUID dlqMessageId, String reason, AuditActor actor, @Nullable UUID requestId) {
        checkReason(reason);
        DlqRow row = newRow(dlqMessageId);
        if (!row.queueName().equals(COMMANDS_DLQ)) {
            throw ApiProblemException.invalidState("Replay of ERP events is not supported yet; discard or wait for "
                    + "ERP event intake");
        }
        JsonNode body = json.readTree(row.bodyJson());
        if (body.has("unparsed") || row.commandId() == null || row.groupId() == null) {
            throw ApiProblemException.invalidState("The message could not be parsed; it cannot be replayed");
        }
        JsonNode aggregate = body.path("aggregate");
        UUID correlationId = row.correlationId() == null ? row.commandId() : row.correlationId();
        AppendedMessage m = outbox.append(new OutboxMessage(Destination.ERP_COMMANDS, body.path("type").asString(),
                row.groupId(), aggregate.path("type").asString("order"), aggregate.path("id").asString(),
                json.writeValueAsString(body.path("payload")), correlationId,
                body.path("causationRef").isString() ? body.path("causationRef").asString() : null,
                row.commandId(), row.id()));
        dlq.action(row.id(), "REPLAY_REQUESTED", m.messageId(), actor.id(), reason);
        audit.append(new AuditEntry(actor, "DLQ_REPLAYED", "dlq_message", row.id().toString(), reason,
                "{\"status\":\"NEW\"}", "{\"status\":\"REPLAY_REQUESTED\",\"replayMessageId\":\"" + m.messageId()
                + "\"}", "SUCCEEDED", requestId, correlationId));
        meters.counter("syncbridge.dlq.replays", "result", "requested").increment();
        return new Replay(row.id(), "REPLAY_REQUESTED", m.messageId());
    }

    @Override
    @Transactional
    public void discard(UUID dlqMessageId, String reason, AuditActor actor, @Nullable UUID requestId) {
        checkReason(reason);
        DlqRow row = newRow(dlqMessageId);
        dlq.action(row.id(), "DISCARDED", null, actor.id(), reason);
        audit.append(new AuditEntry(actor, "DLQ_DISCARDED", "dlq_message", row.id().toString(), reason,
                "{\"status\":\"NEW\"}", "{\"status\":\"DISCARDED\"}", "SUCCEEDED", requestId, row.correlationId()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lock(UUID dlqMessageId) {
        return dlq.lock(dlqMessageId).map(r -> r.status().equals("REPLAY_REQUESTED")).orElse(false);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(UUID dlqMessageId, boolean applied, @Nullable String outcomeCode) {
        String status = applied ? "REPLAYED" : "REPLAYED_STALE";
        dlq.finish(dlqMessageId, status, outcomeCode);
        meters.counter("syncbridge.dlq.replays", "result", status).increment();
    }

    @Override
    public DryRun previewReplay(UUID dlqMessageId) {
        DlqRow row = dlq.find(dlqMessageId).orElseThrow(() -> ApiProblemException.notFound("DLQ message " + dlqMessageId));
        if (!row.status().equals("NEW")) {
            return DryRun.blocked("invalid-state", "DLQ message is " + row.status() + "; only NEW can be actioned");
        }
        if (!row.queueName().equals(COMMANDS_DLQ)) {
            return DryRun.blocked("invalid-state", "Replay of ERP events is not supported yet");
        }
        if (row.commandId() == null || row.groupId() == null || json.readTree(row.bodyJson()).has("unparsed")) {
            return DryRun.blocked("invalid-state", "The message could not be parsed; it cannot be replayed");
        }
        return DryRun.allowed(List.of("re-send " + row.messageType() + " to syncbridge-erp-commands.fifo with commandId "
                        + row.commandId() + " (new message ID, header replayOf=" + row.id() + ")",
                        "mark the DLQ message REPLAY_REQUESTED"), DryRun.Risk.IDEMPOTENT_REPLAY,
                "The ERP stores the response for this Idempotency-Key, so an effect already applied is returned, not "
                        + "applied twice; a replay that finds the step already done is recorded REPLAYED_STALE.");
    }

    @Override
    public DryRun previewDiscard(UUID dlqMessageId) {
        DlqRow row = dlq.find(dlqMessageId).orElseThrow(() -> ApiProblemException.notFound("DLQ message " + dlqMessageId));
        if (!row.status().equals("NEW")) {
            return DryRun.blocked("invalid-state", "DLQ message is " + row.status() + "; only NEW can be actioned");
        }
        return DryRun.allowed(List.of("mark the DLQ message DISCARDED; " + row.messageType() + " is not sent again"),
                DryRun.Risk.MAY_LEAVE_DRIFT, "The record this message was for may now differ between the systems; a "
                        + "reconciliation run finds and repairs that.");
    }

    private DlqRow newRow(UUID id) {
        DlqRow row = dlq.lock(id).orElseThrow(() -> ApiProblemException.notFound("DLQ message " + id));
        if (!row.status().equals("NEW")) {
            throw ApiProblemException.invalidState("DLQ message is " + row.status() + "; only NEW can be actioned");
        }
        return row;
    }

    private static void checkReason(String reason) {
        int n = reason == null ? 0 : reason.strip().length();
        if (n < 10 || n > 500) {
            throw new ApiProblemException(400, "validation", "reason must be 10–500 characters");
        }
    }
}
