package dev.syncbridge.sync.api;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What reconciliation (CMP-08) needs from the sync module (docs/07 §5.1 {@code SyncQueryService} for recon): the
 * canonical form and hash of a field group, the sync map and its activity, the field policies, and the conflict path
 * for operator repairs of two-way groups (FC-35). Entities and groups are those of ENT-05 and ENT-06.
 */
public interface ReconSupport {

    /** A field group's values in canonical form and their hash (docs/12 §2.4), as the sync module computes them. */
    record Canonical(Map<String, @Nullable String> values, String hash) {
    }

    /**
     * One sync record as reconciliation sees it. {@code busy} is true while the record has a pending write in any
     * group, an open conflict case, or (Opportunity) a saga in progress. {@code sfDeleted}: the record was deleted in
     * Salesforce ({@code SF_DELETED}, BR-09).
     */
    record RecordView(UUID id, String entity, @Nullable String sfId, @Nullable String erpId, Instant updatedAt,
                      Map<String, @Nullable String> baseHashes, boolean busy, boolean sfDeleted) {
    }

    Canonical canonical(String entity, String group, Map<String, @Nullable String> values);

    Optional<RecordView> bySfId(String entity, String sfId);

    Optional<RecordView> byErpId(String entity, String erpId);

    /** By Salesforce ID first, then by ERP ID. */
    default Optional<RecordView> bySfIdOrErpId(String entity, @Nullable String sfId, @Nullable String erpId) {
        Optional<RecordView> v = sfId == null ? Optional.empty() : bySfId(entity, sfId);
        return v.isPresent() || erpId == null ? v : byErpId(entity, erpId);
    }

    /** {@code SALESFORCE}, {@code ERP}, or empty for a two-way group or a disabled policy (ENT-06). */
    Optional<String> sourceOfTruth(String entity, String group);

    /** True once the Opportunity's order saga exists and is not compensated (BR-05). */
    boolean orderLive(String opportunityId);

    /** True when the Opportunity has an order saga in any state (a missed order has none, FR-34). */
    boolean orderSagaExists(String opportunityId);

    /** Settings the repair writes need: the standard price book ID (may be null) and multi-currency. */
    @Nullable String standardPricebookId();

    boolean multiCurrency();

    /**
     * Opens (or brings up to date) a field conflict case for a drifted two-way group with both sides' current values,
     * so an operator resolves it through the conflict path (API-23). Requires a sync record; returns the case ID.
     */
    UUID openDriftCase(String entity, @Nullable String sfId, @Nullable String erpId, String group,
                       Map<String, @Nullable String> sfValues, Map<String, @Nullable String> erpValues,
                       UUID correlationId);

    /** The case's status ({@code OPEN}, {@code RESOLVED}, {@code DISMISSED}, {@code SUPERSEDED}); empty if none. */
    Optional<String> caseStatus(UUID caseId);
}
