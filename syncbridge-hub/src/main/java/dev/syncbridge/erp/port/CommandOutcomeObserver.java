package dev.syncbridge.erp.port;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import java.util.Set;

/**
 * A module that is not a command's owner but needs its outcome (docs/07 §5.1 callback technique), e.g. {@code sync}
 * linking an Account to the ERP customer the saga's {@code EnsureCustomer} created. Called in the same TX-05, before
 * the owning {@link CommandOutcomeListener} (lock order, docs/13 §2.2), so it must be idempotent by itself; a failure
 * rolls the whole outcome back for redelivery.
 */
public interface CommandOutcomeObserver {

    Set<ErpCommandType> observes();

    void observe(CommandOutcome outcome);
}
