package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * TX-03 (docs/10 §9): lock the claimed inbox row and re-validate its lease (level 2), run the handler (levels ≥ 4),
 * set the terminal status — one transaction, so the effects and the status commit together or not at all.
 */
@Service
public class InboxApplyService {

    private final InboxClaimer claimer;
    private final Map<Class<?>, InboxHandler<?>> handlers = new HashMap<>();

    public InboxApplyService(InboxClaimer claimer, List<InboxHandler<?>> all) {
        this.claimer = claimer;
        for (InboxHandler<?> h : all) {
            if (handlers.putIfAbsent(h.type(), h) != null) {
                throw new IllegalStateException("two inbox handlers for " + h.type().getSimpleName());
            }
        }
    }

    @Transactional
    public Outcome apply(InboxClaim claim, Object canonical) {
        claimer.lockForApply(claim);
        Outcome outcome = handlerFor(canonical).apply(claim, canonical);
        claimer.finish(claim, outcome.status(), outcome.note());
        return outcome;
    }

    @SuppressWarnings("unchecked")
    private InboxHandler<Object> handlerFor(Object canonical) {
        InboxHandler<?> h = handlers.get(canonical.getClass());
        if (h == null) {
            throw new SyncBridgeException(ErrorCode.INTERNAL,
                    "no inbox handler for " + canonical.getClass().getSimpleName());
        }
        return (InboxHandler<Object>) h;
    }
}
