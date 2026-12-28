package dev.syncbridge.salesforce.port;

import java.util.UUID;

public interface ConsoleCharges {
    int reserve(String org, UUID request);
    boolean report(String org, UUID request);

    /** Returns an unreported charge whose call was refused before it was made. */
    void release(String org, UUID request);
}
