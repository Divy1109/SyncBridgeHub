package dev.syncbridge.ingest.application;

/** A fenced write changed nothing: a newer listener leader exists (RC-05). The transaction rolls back. */
public class LostLeadershipException extends RuntimeException {

    public LostLeadershipException(String channel, long epoch) {
        super("listener epoch " + epoch + " was fenced out on " + channel);
    }
}
