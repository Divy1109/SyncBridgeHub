package dev.syncbridge.recon.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * One field group of one record as both systems hold it now, with the canonical hashes the sync module computes
 * (docs/12 §2.4), and the diff it makes, if any (FR-28, FR-30). A side that does not have the record is null.
 *
 * @param sourceOfTruth {@code SALESFORCE}, {@code ERP} or null for a two-way group (field policy, ADR-0012)
 */
public record GroupComparison(String entity, String group, @Nullable String sfId, @Nullable String erpId,
                              @Nullable Map<String, @Nullable String> sf, @Nullable Map<String, @Nullable String> erp,
                              @Nullable String sfHash, @Nullable String erpHash, @Nullable String sourceOfTruth) {

    /** What a run records for this group: nothing when both sides agree. */
    public Optional<Planned> plan() {
        if (sf == null && erp == null) {
            return Optional.empty();
        }
        if (sf == null) {
            boolean erpOwned = "ERP".equals(sourceOfTruth);
            return Optional.of(new Planned(DiffType.MISSING_IN_SALESFORCE,
                    erpOwned ? RepairAction.WRITE_TO_SALESFORCE : RepairAction.NONE, erpOwned));
        }
        if (erp == null) {
            return Optional.of(new Planned(DiffType.MISSING_IN_ERP, RepairAction.NONE, false));
        }
        if (java.util.Objects.equals(sfHash, erpHash)) {
            return Optional.empty();
        }
        DiffType type = "erp_status".equals(group) ? DiffType.STATUS_MISMATCH : DiffType.FIELD_MISMATCH;
        if ("ERP".equals(sourceOfTruth)) {
            return Optional.of(new Planned(type, RepairAction.WRITE_TO_SALESFORCE, true));
        }
        if ("SALESFORCE".equals(sourceOfTruth)) {
            // v1 has no ERP command that changes only one group, so a Salesforce-owned group is reported
            return Optional.of(new Planned(type, RepairAction.SEND_TO_ERP, false));
        }
        return Optional.of(new Planned(type, RepairAction.NONE, false)); // two-way: an operator decides (FC-35)
    }

    /** {@code details} of the diff: both sides' values and hashes (ENT-16). */
    public Map<String, @Nullable Object> details() {
        Map<String, @Nullable Object> d = new LinkedHashMap<>();
        d.put("salesforce", sf);
        d.put("erp", erp);
        d.put("sfHash", sfHash);
        d.put("erpHash", erpHash);
        return d;
    }

    public record Planned(DiffType type, RepairAction action, boolean autoRepairable) {
    }
}
