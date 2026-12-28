package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.RequestIdContext;
import dev.syncbridge.platform.port.AuditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** FR-36: joins the caller's transaction so the action and its audit row commit together. */
@Service
class AuditLogService implements AuditLog {

    private final AuditRepository audits;

    AuditLogService(AuditRepository audits) {
        this.audits = audits;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void append(AuditEntry entry) {
        if (entry.requestId() == null && RequestIdContext.current().isPresent()) { // the ops mutation's key
            entry = new AuditEntry(entry.actor(), entry.action(), entry.targetType(), entry.targetId(), entry.reason(),
                    entry.beforeJson(), entry.afterJson(), entry.outcome(), RequestIdContext.current().get(),
                    entry.correlationId());
        }
        audits.insert(entry);
    }
}
