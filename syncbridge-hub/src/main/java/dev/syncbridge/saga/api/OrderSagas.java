package dev.syncbridge.saga.api;

import java.util.UUID;

/**
 * Starts order sagas inside the caller's TX-03 ({@code MANDATORY}). One saga per Opportunity, ever (BR-01): a second
 * start for the same Opportunity changes nothing and answers {@link StartResult#DUPLICATE_BUSINESS_KEY}.
 */
public interface OrderSagas {

    enum StartResult {
        STARTED, REJECTED, DUPLICATE_BUSINESS_KEY
    }

    /** WF-03 step 1–2: saga {@code RUNNING} with S1 {@code ENSURE_CUSTOMER} dispatched. */
    StartResult start(OrderSnapshot order, long sourceInboxEventId);

    /**
     * Whether the ERP may hold this Opportunity's order (BR-05, BR-06): its saga is started, running, completed or
     * waiting for an operator. A rejected or compensated saga, or none, answers false. A plain read, no lock.
     */
    boolean orderLive(String opportunityId);

    /** True while the Opportunity's order saga is STARTED, RUNNING or COMPENSATING (reconciliation skips it, FR-29). */
    boolean inProgress(String opportunityId);

    /** True when the Opportunity has an order saga in any state. */
    boolean exists(String opportunityId);

    /**
     * The order failed validation (BR-02/BR-03): saga {@code COMPENSATING} with only C0 (Salesforce {@code FAILED} and
     * {@code salesforceMessage}); nothing is sent to the ERP.
     */
    StartResult reject(String opportunityId, UUID correlationId, String failureReason, String salesforceMessage,
                       long sourceInboxEventId);
}
