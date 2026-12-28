package dev.syncbridge.recon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** FR-28/FR-30: what a run records for one group, by the field policy's source of truth. */
class GroupComparisonTest {

    private static final Map<String, String> A = Map.of("v", "a");
    private static final Map<String, String> B = Map.of("v", "b");

    private static Optional<GroupComparison.Planned> plan(String group, Map<String, String> sf, Map<String, String> erp,
                                                          String sfHash, String erpHash, String owner) {
        return new GroupComparison("e", group, "sf", "erp", sf, erp, sfHash, erpHash, owner).plan();
    }

    @Test // FR-28: equal hashes are no diff
    void equalHashesAreNoDiff() {
        assertThat(plan("core", A, A, "h", "h", "ERP")).isEmpty();
    }

    @Test // FR-30: an ERP-owned group is repaired automatically by a Salesforce write
    void erpOwnedMismatchIsAutoRepairedInSalesforce() {
        assertThat(plan("list_price", A, B, "1", "2", "ERP")).contains(
                new GroupComparison.Planned(DiffType.FIELD_MISMATCH, RepairAction.WRITE_TO_SALESFORCE, true));
        assertThat(plan("erp_status", A, B, "1", "2", "ERP")).contains(
                new GroupComparison.Planned(DiffType.STATUS_MISMATCH, RepairAction.WRITE_TO_SALESFORCE, true));
        assertThat(plan("core", null, B, null, "2", "ERP")).contains(
                new GroupComparison.Planned(DiffType.MISSING_IN_SALESFORCE, RepairAction.WRITE_TO_SALESFORCE, true));
    }

    @Test // FR-30, FC-35: Salesforce-owned and two-way groups are reported, never repaired automatically
    void otherGroupsWaitForAnOperator() {
        assertThat(plan("name", A, B, "1", "2", "SALESFORCE")).contains(
                new GroupComparison.Planned(DiffType.FIELD_MISMATCH, RepairAction.SEND_TO_ERP, false));
        assertThat(plan("shipping_address", A, B, "1", "2", null)).contains(
                new GroupComparison.Planned(DiffType.FIELD_MISMATCH, RepairAction.NONE, false));
        assertThat(plan("name", A, null, "1", null, "SALESFORCE")).contains(
                new GroupComparison.Planned(DiffType.MISSING_IN_ERP, RepairAction.NONE, false));
    }
}
