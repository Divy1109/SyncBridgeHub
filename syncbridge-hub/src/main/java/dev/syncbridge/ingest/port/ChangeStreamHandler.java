package dev.syncbridge.ingest.port;

import dev.syncbridge.platform.domain.SyncBridgeException;
import java.util.List;

/**
 * Receives a change stream (WF-01). Callbacks for one stream never overlap. The handler asks for more events with
 * {@link ChangeStream#request} only after it has stored the batch (TX-01), which is the flow control of docs/12 §2.2.
 */
public interface ChangeStreamHandler {

    /** A batch of events; {@code latest} is the newest replay ID the server reported. */
    void onEvents(List<StreamEvent> events, ReplayId latest);

    /** No events, but the channel's position moved (keep-alive); store it so the checkpoint stays fresh. */
    void onKeepAlive(ReplayId latest);

    /**
     * The stream ended. Codes: {@code SF_AUTH} (token rejected; already dropped, reconnect re-mints),
     * {@code SF_REPLAY_INVALID} (gap procedure FR-04), otherwise retryable ({@code SF_5XX}, {@code SF_TIMEOUT}).
     */
    void onFailure(SyncBridgeException failure);
}
