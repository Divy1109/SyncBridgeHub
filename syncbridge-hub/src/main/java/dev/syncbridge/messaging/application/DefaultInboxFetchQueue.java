package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.InboxFetchQueue;
import dev.syncbridge.messaging.port.InboxFetchRepository;
import java.time.Duration;
import java.util.List;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Claims and releases commit on their own; a close joins the caller's transaction with the snapshot insert. */
public class DefaultInboxFetchQueue implements InboxFetchQueue {

    private final InboxFetchRepository rows;

    public DefaultInboxFetchQueue(InboxFetchRepository rows) {
        this.rows = rows;
    }

    @Override
    @Transactional
    public List<FetchTask> claim(String worker, int limit, Duration lease) {
        return rows.claim(worker, limit, lease);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean close(long id, String worker, String note) {
        return rows.close(id, worker, note);
    }

    @Override
    @Transactional
    public void release(long id, String worker, Duration delay, String errorCode) {
        rows.release(id, worker, delay, errorCode);
    }
}
