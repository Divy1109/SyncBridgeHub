package dev.syncbridge.ingest.port;

import java.util.Arrays;
import java.util.HexFormat;

/** An opaque Pub/Sub replay ID (bytes), with value equality. */
public final class ReplayId {

    private final byte[] bytes;

    private ReplayId(byte[] bytes) {
        this.bytes = bytes.clone();
    }

    public static ReplayId of(byte[] bytes) {
        return new ReplayId(bytes);
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    public boolean isEmpty() {
        return bytes.length == 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ReplayId r && Arrays.equals(bytes, r.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return HexFormat.of().formatHex(bytes);
    }
}
