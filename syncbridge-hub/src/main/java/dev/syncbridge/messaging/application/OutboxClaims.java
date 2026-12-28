package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.port.OutboxRepository;
import dev.syncbridge.messaging.port.OutboxRepository.ClaimedOutbox;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** TX-04's transactions: the claim commits before the send; each mark is its own short transaction (CR-07). */
@Service
public class OutboxClaims {

    private final OutboxRepository outbox;

    public OutboxClaims(OutboxRepository outbox) {
        this.outbox = outbox;
    }

    @Transactional
    public List<ClaimedOutbox> claim(int max, Duration lease, String workerId) {
        return outbox.claimHeads(max, lease, workerId);
    }

    @Transactional
    public boolean published(ClaimedOutbox c, String sqsMessageId) {
        return outbox.markPublished(c.id(), c.claimedBy(), sqsMessageId);
    }

    @Transactional
    public boolean failed(ClaimedOutbox c, String error, Duration retryIn) {
        return outbox.markFailed(c.id(), c.claimedBy(), error.length() <= 2000 ? error : error.substring(0, 2000),
                retryIn);
    }
}
