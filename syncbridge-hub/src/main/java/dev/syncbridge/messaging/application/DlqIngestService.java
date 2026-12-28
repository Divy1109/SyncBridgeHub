package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.port.DlqRepository;
import dev.syncbridge.messaging.port.DlqRepository.NewDlqMessage;
import dev.syncbridge.platform.api.IdGenerator;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * WF-12 ingest of one DLQ message into ENT-14 ({@code NEW}), idempotent on {@code (queue, SQS message ID)}; the caller
 * deletes the SQS message only after this commits. The failure code comes from the {@code failureCode} attribute the
 * consumers set when they dead-letter at once, else from ENT-13 for the command (receive count exhausted).
 */
@Service
public class DlqIngestService {

    /** One received DLQ message. */
    public record Received(String queueName, String sqsMessageId, @Nullable String groupId,
                           @Nullable String deduplicationId, String body, Map<String, String> attributes) {
    }

    private final DlqRepository dlq;
    private final IdGenerator ids;
    private final JsonMapper json;

    public DlqIngestService(DlqRepository dlq, IdGenerator ids, JsonMapper json) {
        this.dlq = dlq;
        this.ids = ids;
        this.json = json;
    }

    @Transactional
    public boolean ingest(Received m) {
        JsonNode envelope = parse(m.body());
        boolean parsed = envelope != null && envelope.isObject();
        String type = parsed ? text(envelope, "type") : null;
        UUID commandId = parsed ? uuid(text(envelope, "commandId")) : null;
        UUID correlationId = parsed ? uuid(text(envelope, "correlationId")) : null;
        String body;
        if (parsed) {
            body = m.body();
        } else {
            ObjectNode wrapper = json.createObjectNode();
            wrapper.put("unparsed", m.body());
            body = json.writeValueAsString(wrapper);
        }
        String code = m.attributes().get("failureCode");
        if (code == null && commandId != null) {
            code = dlq.lastFailureCode(commandId.toString()).orElse(null);
        }
        ObjectNode attributes = json.createObjectNode();
        m.attributes().forEach(attributes::put);
        return dlq.insert(new NewDlqMessage(ids.newId(), m.queueName(), m.sqsMessageId(), m.groupId(),
                m.deduplicationId(), type, commandId, body, json.writeValueAsString(attributes), code,
                correlationId));
    }

    private @Nullable JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static @Nullable String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isValueNode() && !v.isNull() ? v.asString() : null;
    }

    private static @Nullable UUID uuid(@Nullable String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
