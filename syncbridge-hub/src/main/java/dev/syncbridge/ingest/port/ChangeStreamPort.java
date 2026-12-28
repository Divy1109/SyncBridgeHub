package dev.syncbridge.ingest.port;

/** Owned by {@code ingest}, implemented by the Salesforce connector (docs/07 CMP-02, CMP-10). */
public interface ChangeStreamPort {

    /**
     * Opens one stream on {@code channel} (e.g. {@code /data/AccountChangeEvent}) and requests {@code initialRequest}
     * events.
     */
    ChangeStream subscribe(String channel, StartPosition start, int initialRequest, ChangeStreamHandler handler);
}
