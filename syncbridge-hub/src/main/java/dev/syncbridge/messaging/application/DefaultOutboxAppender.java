package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.OutboxAppender;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.messaging.port.OutboxRepository;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Builds the docs/12 §4.2 envelope and inserts ENT-12 (lock level 10) in the caller's transaction. */
@Service
public class DefaultOutboxAppender implements OutboxAppender {

    static final int MAX_BODY_BYTES = 64 * 1024;
    private final OutboxRepository outbox;
    private final IdGenerator ids;
    private final ClockPort clock;
    private final JsonMapper json;

    public DefaultOutboxAppender(OutboxRepository outbox, IdGenerator ids, ClockPort clock, JsonMapper json) {
        this.outbox = outbox;
        this.ids = ids;
        this.clock = clock;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AppendedMessage append(OutboxMessage m) {
        UUID messageId = ids.newId();
        UUID commandId = m.commandId() == null ? messageId : m.commandId();
        ObjectNode envelope = json.createObjectNode();
        envelope.put("messageId", messageId.toString());
        envelope.put("commandId", commandId.toString());
        envelope.put("type", m.type());
        envelope.put("schemaVersion", 1);
        envelope.put("occurredAt", clock.now().toString());
        envelope.put("correlationId", m.correlationId().toString());
        envelope.put("causationRef", m.causationRef());
        envelope.put("replayOf", m.replayOf() == null ? null : m.replayOf().toString());
        ObjectNode aggregate = envelope.putObject("aggregate");
        aggregate.put("type", m.aggregateType());
        aggregate.put("id", m.aggregateId());
        envelope.set("payload", json.readTree(m.payloadJson()));
        String body = json.writeValueAsString(envelope);
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            throw new SyncBridgeException(ErrorCode.PAYLOAD_TOO_LARGE,
                    m.type() + " for " + m.groupId() + " is larger than 64 KB");
        }
        long id = outbox.insert(messageId, commandId, m.destination(), m.type(), m.groupId(), m.aggregateType(),
                m.aggregateId(), body, m.correlationId(), m.causationRef());
        return new AppendedMessage(id, messageId, commandId);
    }
}
