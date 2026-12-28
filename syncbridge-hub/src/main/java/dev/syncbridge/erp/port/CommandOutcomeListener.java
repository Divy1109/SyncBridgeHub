package dev.syncbridge.erp.port;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import java.util.Set;

/**
 * Callee-owned callback (docs/07 §5.1): the module that sends a command type implements this to learn its outcome. It is
 * called inside TX-05 ({@code MANDATORY} transaction) and must be idempotent by {@code commandId}: the same outcome can
 * arrive more than once (SQS at-least-once, redelivery after a crash before delete), and a duplicate for an
 * already-recorded step must be ignored (WF-06). Exactly one listener may handle each type.
 */
public interface CommandOutcomeListener {

    Set<ErpCommandType> handles();

    /**
     * Takes the outcome in the caller's transaction (TX-05).
     *
     * @return true if it changed the owner's state; false for a duplicate, late or unmatched outcome (a DLQ replay of
     *     it is then {@code REPLAYED_STALE}, WF-12)
     */
    boolean onOutcome(CommandOutcome outcome);
}
