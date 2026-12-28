package dev.syncbridge.recon;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.recon.application.ReconWriteOutcomes;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** FC-46: a console repair whose Salesforce write fails says why, and keeps the operator's reason. */
class RepairFailureIT extends AbstractReconIT {

    @Autowired
    ReconWriteOutcomes outcomes;
    @Autowired
    TransactionTemplate transactions;

    @Test
    void aFailedRepairWriteKeepsSalesforcesErrorOnTheDiff() { // FC-46, API-29
        UUID run = UUID.randomUUID();
        UUID diff = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO recon.reconciliation_run (id, trigger, scope, requested_by, correlation_id, status,
                                                      started_at, completed_at)
                VALUES (:run, 'OPERATOR', '{price}', 'operator-7', gen_random_uuid(), 'COMPLETED', now(), now())""")
                .param("run", run).update();
        jdbc.sql("""
                INSERT INTO recon.reconciliation_diff (id, run_id, entity, erp_id, diff_type, repair_action, status,
                                                       repair_ref, actioned_by, action_reason, actioned_at)
                VALUES (:id, :run, 'price', 'P-000101:INR', 'MISSING_IN_SALESFORCE', 'WRITE_TO_SALESFORCE',
                        'REPAIR_QUEUED', 'sf_write:4', 'operator-7', 'Price book ID now set; repair the price', now())""")
                .param("id", diff).param("run", run).update();

        transactions.executeWithoutResult(s -> outcomes.onWriteOutcome(new SfWriteOutcome(4, "PricebookEntry",
                "P-000101:INR", Map.of("UnitPrice", 12500), new WriteOrigin(WriteOrigin.Kind.RECON, "recon:" + diff,
                true), SfWriteOutcome.Status.FAILED, "INSUFFICIENT_ACCESS_ON_CROSS_REFERENCE_ENTITY",
                "insufficient access rights on cross-reference id", UUID.randomUUID())));

        Map<String, Object> d = jdbc.sql("""
                SELECT status, action_reason, details #>> '{repairFailure,code}' AS code,
                       details #>> '{repairFailure,message}' AS message
                  FROM recon.reconciliation_diff WHERE id = :id""").param("id", diff).query().singleRow();
        assertThat(d).containsEntry("status", "REPAIR_FAILED")
                .containsEntry("code", "INSUFFICIENT_ACCESS_ON_CROSS_REFERENCE_ENTITY")
                .containsEntry("message", "insufficient access rights on cross-reference id")
                .containsEntry("action_reason", "Price book ID now set; repair the price");
    }
}
