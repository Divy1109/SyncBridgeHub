package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.InboxActions;
import dev.syncbridge.messaging.port.InboxActionRepository;
import dev.syncbridge.messaging.port.InboxActionRepository.Row;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.DryRun;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API-09 and API-10: retry or skip a quarantined inbox event (FR-38, WF-04); the event is head of its key. */
@Service
public class DefaultInboxActions implements InboxActions {

    private final InboxActionRepository inbox;
    private final AuditLog audit;

    public DefaultInboxActions(InboxActionRepository inbox, AuditLog audit) {
        this.inbox = inbox;
        this.audit = audit;
    }

    @Override
    @Transactional
    public void retry(long id, String reason, AuditActor actor) {
        Row row = quarantined(id);
        inbox.retry(id);
        audit.append(new AuditEntry(actor, "INBOX_EVENT_RETRIED", "inbox_event", Long.toString(id), reason,
                "{\"status\":\"QUARANTINED\",\"lastErrorCode\":" + quoted(row.lastErrorCode()) + "}",
                "{\"status\":\"RECEIVED\",\"attempts\":0}", "SUCCEEDED", null, row.correlationId()));
    }

    @Override
    @Transactional
    public Skipped skip(long id, String reason, AuditActor actor) {
        Row row = quarantined(id);
        inbox.skip(id, "skipped by " + (actor.name() == null ? actor.type() : actor.name()) + ": " + reason);
        audit.append(new AuditEntry(actor, "INBOX_EVENT_SKIPPED", "inbox_event", Long.toString(id), reason,
                "{\"status\":\"QUARANTINED\"}", "{\"status\":\"SKIPPED\"}", "SUCCEEDED", null,
                row.correlationId()));
        return new Skipped(row.source(), row.entity(), row.entityId());
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewRetry(long id) {
        Row row = inbox.find(id).orElseThrow(() -> ApiProblemException.notFound("Inbox event " + id));
        if (!row.status().equals("QUARANTINED")) {
            return DryRun.blocked("invalid-state", "Inbox event " + id + " is " + row.status());
        }
        return DryRun.allowed(List.of("set inbox event " + id + " RECEIVED with attempts 0, due now",
                        "process " + row.eventType() + " " + row.entity() + " " + row.entityId() + " again; it is head "
                                + "of its key, so later events of the record wait for it"), DryRun.Risk.NONE,
                "Applying an event is idempotent by its source version; nothing outside the hub repeats.");
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewSkip(long id) {
        Row row = inbox.find(id).orElseThrow(() -> ApiProblemException.notFound("Inbox event " + id));
        if (!row.status().equals("QUARANTINED")) {
            return DryRun.blocked("invalid-state", "Inbox event " + id + " is " + row.status());
        }
        return DryRun.allowed(List.of("set inbox event " + id + " SKIPPED", "apply the later events of "
                        + row.entity() + " " + row.entityId(), "queue a resync of the record when one exists"),
                DryRun.Risk.MAY_LEAVE_DRIFT, "The skipped change is never applied; the queued resync or a "
                        + "reconciliation run brings the record back in line.");
    }

    private Row quarantined(long id) {
        Row row = inbox.lock(id).orElseThrow(() -> ApiProblemException.notFound("Inbox event " + id));
        if (!row.status().equals("QUARANTINED")) {
            throw ApiProblemException.invalidState("Inbox event " + id + " is " + row.status()
                    + "; only QUARANTINED events can be retried or skipped");
        }
        return row;
    }

    private static String quoted(String s) {
        return s == null ? "null" : "\"" + s.replace("\"", "") + "\"";
    }
}
