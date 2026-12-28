package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.InboxActivity;
import dev.syncbridge.messaging.port.InboxRepository;

/** {@link InboxActivity} over the inbox table (read-only, no transaction needed). */
public class DefaultInboxActivity implements InboxActivity {

    private final InboxRepository inbox;

    public DefaultInboxActivity(InboxRepository inbox) {
        this.inbox = inbox;
    }

    @Override
    public boolean pending(String entity, String entityId) {
        return inbox.hasOpen(entity, entityId);
    }
}
