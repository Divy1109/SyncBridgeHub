package dev.syncbridge.salesforce.port;

import java.util.Optional;

/** The GLOBAL row of ENT-09 as API-35 changes it. */
public interface BudgetShareRepository {

    record Share(int sharePercent, long version) {
    }

    /** {@code SELECT … FOR UPDATE}. */
    Optional<Share> lockGlobal();

    void setShare(int sharePercent);
}
