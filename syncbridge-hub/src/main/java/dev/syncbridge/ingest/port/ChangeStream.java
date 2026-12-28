package dev.syncbridge.ingest.port;

/** An open subscription. */
public interface ChangeStream {

    /** Asks the server for up to {@code n} more events. */
    void request(int n);

    /** Closes the stream; no callbacks follow. */
    void cancel();
}
