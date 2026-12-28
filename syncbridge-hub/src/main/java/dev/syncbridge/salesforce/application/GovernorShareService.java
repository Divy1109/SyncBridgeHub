package dev.syncbridge.salesforce.application;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.salesforce.api.GovernorActions;
import dev.syncbridge.salesforce.port.BudgetShareRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API-35 behind {@link GovernorActions} (ADR-0011): the refresh job recomputes refill rates from the new share. */
@Service
public class GovernorShareService implements GovernorActions {

    private final BudgetShareRepository budget;
    private final AuditLog audit;

    public GovernorShareService(BudgetShareRepository budget, AuditLog audit) {
        this.budget = budget;
        this.audit = audit;
    }

    @Override
    @Transactional
    public void changeShare(int sharePercent, String reason, long expectedVersion, AuditActor actor) {
        if (sharePercent < 1 || sharePercent > 90) {
            throw new IllegalArgumentException("sharePercent must be between 1 and 90");
        }
        BudgetShareRepository.Share now = budget.lockGlobal()
                .orElseThrow(() -> new IllegalStateException("no GLOBAL api_budget row"));
        if (now.version() != expectedVersion) {
            throw ApiProblemException.conflictChanged("The governor share changed since it was read", now.version());
        }
        budget.setShare(sharePercent);
        audit.append(new AuditEntry(actor, "GOVERNOR_SHARE_CHANGED", "api_budget", "GLOBAL", reason,
                "{\"sharePercent\":" + now.sharePercent() + ",\"version\":" + now.version() + "}",
                "{\"sharePercent\":" + sharePercent + ",\"version\":" + (now.version() + 1) + "}", "SUCCEEDED", null,
                CorrelationContext.current().orElse(null)));
    }
}
