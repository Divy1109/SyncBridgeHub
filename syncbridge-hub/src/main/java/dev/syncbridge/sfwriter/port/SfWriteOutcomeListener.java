package dev.syncbridge.sfwriter.port;

import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import java.util.Set;

/**
 * Callee-owned callback (docs/07 §5.1): the module behind an origin kind learns the outcome of its writes, inside TX-07
 * ({@code MANDATORY}). Must be idempotent by {@code (requestId, origin.ref)}: a crash after the commit of TX-07 cannot
 * repeat it, but a resend after a lost lease can report a request again. One listener per origin kind.
 */
public interface SfWriteOutcomeListener {

    Set<WriteOrigin.Kind> origins();

    void onWriteOutcome(SfWriteOutcome outcome);
}
