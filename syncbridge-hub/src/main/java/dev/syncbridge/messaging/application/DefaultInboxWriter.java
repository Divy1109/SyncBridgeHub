package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.messaging.port.InboxRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link InboxWriter} in the caller's transaction (TX-01; {@code MANDATORY} so it can never run on its own). */
@Service
class DefaultInboxWriter implements InboxWriter {

    private final InboxRepository inbox;

    DefaultInboxWriter(InboxRepository inbox) {
        this.inbox = inbox;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Result store(List<NewInboxEvent> events) {
        int inserted = 0;
        int duplicates = 0;
        for (NewInboxEvent e : events) {
            if (inbox.insertIfAbsent(e, sha256(e.payloadJson()))) {
                inserted++;
            } else {
                inbox.recordDuplicate(e);
                duplicates++;
            }
        }
        return new Result(inserted, duplicates);
    }

    static byte[] sha256(String payload) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
