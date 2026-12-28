package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.CommandOutcomeListener;
import dev.syncbridge.erp.port.CommandOutcomeObserver;
import dev.syncbridge.messaging.api.DlqReplayTracker;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * TX-05: hands an outcome to the listener that owns its command type, in one transaction with whatever that listener
 * writes (step log, saga state, next outbox row). The SQS message is deleted only after this commits.
 */
public class CommandOutcomeDispatcher {

    private final Map<ErpCommandType, CommandOutcomeListener> byType = new EnumMap<>(ErpCommandType.class);
    private final Map<ErpCommandType, List<CommandOutcomeObserver>> observers = new EnumMap<>(ErpCommandType.class);
    private final DlqReplayTracker replays;

    public CommandOutcomeDispatcher(List<CommandOutcomeListener> listeners, DlqReplayTracker replays) {
        this(listeners, List.of(), replays);
    }

    public CommandOutcomeDispatcher(List<CommandOutcomeListener> listeners, List<CommandOutcomeObserver> observing,
                                    DlqReplayTracker replays) {
        this.replays = replays;
        for (CommandOutcomeObserver o : observing) {
            for (ErpCommandType t : o.observes()) {
                observers.computeIfAbsent(t, x -> new java.util.ArrayList<>()).add(o);
            }
        }
        for (CommandOutcomeListener l : listeners) {
            for (ErpCommandType t : l.handles()) {
                CommandOutcomeListener previous = byType.put(t, l);
                if (previous != null) {
                    throw new IllegalStateException("Two outcome listeners handle " + t + ": "
                            + previous.getClass().getName() + " and " + l.getClass().getName());
                }
            }
        }
    }

    public boolean hasListener(ErpCommandType type) {
        return byType.containsKey(type);
    }

    @Transactional
    public void dispatch(CommandOutcome outcome) {
        CommandOutcomeListener listener = byType.get(outcome.type());
        if (listener == null) {
            throw new IllegalStateException("No CommandOutcomeListener handles " + outcome.type());
        }
        // a DLQ replay closes its ENT-14 row; the row (lock level 3) is locked before the owner's rows
        UUID replayOf = outcome.replayOf();
        boolean closesReplay = replayOf != null && outcome.status() != CommandOutcome.Status.FAILED_RETRYABLE
                && replays.lock(replayOf);
        // observers first: a sync_record (level 4) is locked before the owner's saga rows (levels 6 and 7);
        // an observer must therefore be idempotent on its own, since the owner may still find the outcome stale
        for (CommandOutcomeObserver o : observers.getOrDefault(outcome.type(), List.of())) {
            o.observe(outcome);
        }
        boolean applied = listener.onOutcome(outcome);
        if (closesReplay) {
            replays.finish(replayOf, applied, outcome.code() == null ? null : outcome.code().name());
        }
    }
}
