package dev.syncbridge.ingest.port;

import org.jspecify.annotations.Nullable;

/** Where a subscription starts (docs/12 §2.2): the stored replay ID, or {@code LATEST} on first start. */
public record StartPosition(Kind kind, @Nullable ReplayId replayId) {

    public enum Kind { LATEST, EARLIEST, CUSTOM }

    public static StartPosition latest() {
        return new StartPosition(Kind.LATEST, null);
    }

    public static StartPosition earliest() {
        return new StartPosition(Kind.EARLIEST, null);
    }

    public static StartPosition after(ReplayId replayId) {
        return new StartPosition(Kind.CUSTOM, replayId);
    }
}
