package dev.syncbridge.sync.domain;

import dev.syncbridge.platform.domain.ErrorCode;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An order submission whose snapshot was readable but broke BR-02/BR-03: it still starts its saga, which only runs C0
 * (Salesforce {@code FAILED} with the reason) and never calls the ERP (docs/13 §4.1, BR-02).
 */
public record RejectedOrder(String opportunityId, UUID correlationId, List<Violation> violations) {

    public RejectedOrder {
        violations = List.copyOf(violations);
    }

    /** Stable code of the first violation, as {@link ValidationException} classifies it. */
    public ErrorCode code() {
        return violations.isEmpty() ? ErrorCode.VALIDATION_FAILED : violations.getFirst().code();
    }

    public String reason() {
        return code() + ": " + violations.stream().map(Violation::toString).collect(Collectors.joining("; "));
    }

    /** For {@code SB_Sync_Message__c}: every violation, as the operator sees it. */
    public String salesforceMessage() {
        return "Order not sent to the ERP: "
                + violations.stream().map(Violation::message).collect(Collectors.joining("; ")) + ".";
    }
}
