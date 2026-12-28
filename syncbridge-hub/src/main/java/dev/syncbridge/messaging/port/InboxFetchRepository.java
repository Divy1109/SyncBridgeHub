package dev.syncbridge.messaging.port;

import dev.syncbridge.messaging.api.InboxFetchQueue.FetchTask;
import java.time.Duration;
import java.util.List;

/** ENT-01 {@code NEEDS_FETCH} rows (lock level 2); see {@link dev.syncbridge.messaging.api.InboxFetchQueue}. */
public interface InboxFetchRepository {

    List<FetchTask> claim(String worker, int limit, Duration lease);

    boolean close(long id, String worker, String note);

    void release(long id, String worker, Duration delay, String errorCode);
}
