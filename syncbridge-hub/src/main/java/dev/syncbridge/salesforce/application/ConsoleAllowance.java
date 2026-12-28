package dev.syncbridge.salesforce.application;

import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.port.ApiGovernor;
import dev.syncbridge.salesforce.port.ConsoleCharges;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CHG-10: the console's delegated Salesforce calls are charged to a rolling per-org console allowance and to the
 * governor's REPAIR lane before the BFF makes them (C05 §6, ADR-0022).
 */
@Service
public class ConsoleAllowance {
    private final ConsoleCharges charges;
    private final ApiGovernor governor;
    private final TransactionTemplate tx;

    public ConsoleAllowance(ConsoleCharges charges, ApiGovernor governor, PlatformTransactionManager transactions) {
        this.charges = charges;
        this.governor = governor;
        this.tx = new TransactionTemplate(transactions);
    }

    /**
     * Returns the console allowance left after this charge, or -1 when the allowance is spent or the request ID was
     * already used. docs/13 §2 (TX-10): the charge commits in its own short transaction under the per-org lock; the
     * governor token is then taken outside any transaction, where {@code acquire} may wait without holding that lock
     * or the budget rows. A governor refusal returns the charge and is rethrown; a lost response never does (fail
     * closed).
     */
    public int permit(String org, UUID request) {
        Integer remaining = tx.execute(status -> charges.reserve(org, request));
        if (remaining == null || remaining < 0) {
            return -1;
        }
        try {
            governor.acquire(Lane.REPAIR, 1);
        } catch (SyncBridgeException refused) {
            tx.executeWithoutResult(status -> charges.release(org, request));
            throw refused;
        }
        return remaining;
    }

    @Transactional
    public boolean feedback(String org, UUID request, int status, String usage, boolean limited) {
        if (!charges.report(org, request)) {
            return false;
        }
        ApiUsage.parse(usage).ifPresent(governor::observe);
        if (limited && status == 403) {
            governor.limitExceeded("console REQUEST_LIMIT_EXCEEDED");
        } else if (status >= 200 && status < 300) {
            governor.succeeded();
        }
        return true;
    }
}
