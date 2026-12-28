package dev.syncbridge.sfwriter.port;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Observes every successful write, whoever asked for it, inside TX-07: the sync module stores the hash of the written
 * field groups so the CDC event the write causes is recognised as an echo (docs/12 §2.5 step 2).
 */
public interface SfWrittenValuesListener {

    void onWritten(String sobject, String recordKey, Map<String, @Nullable Object> fields);
}
