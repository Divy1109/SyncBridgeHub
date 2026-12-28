package dev.syncbridge.recon;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import dev.syncbridge.fixtures.AbstractOrderIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.recon.application.ReconciliationRunner;
import dev.syncbridge.recon.application.RepairService;
import dev.syncbridge.recon.application.RepairVerifier;
import dev.syncbridge.recon.domain.ReconRun;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * WF-11 against WireMock Salesforce (SOQL on the REPAIR lane, composite writes) and WireMock ERP (export API). The
 * test clock stands at 09:41 UTC; records stamped two hours earlier are settled, records stamped within 15 minutes
 * are in flight (FR-29).
 */
@TestPropertySource(properties = "syncbridge.sync.standard-pricebook-id=01sJ0000000StdPbAAA")
abstract class AbstractReconIT extends AbstractOrderIT {

    static final String QUERY = "/services/data/v66.0/query";
    /** Settled: two hours before the test clock, in each side's own format. */
    static final String SF_SETTLED = "2026-12-12T07:41:00.000+0000";
    static final String ERP_SETTLED = "2026-12-12T07:41:00Z";

    @Autowired
    ReconciliationRunner runner;
    @Autowired
    RepairService repairs;
    @Autowired
    RepairVerifier verifier;

    /** A SOQL answer for every query whose text contains {@code fragment}. */
    MappingBuilder soql(String fragment) {
        return get(urlPathEqualTo(QUERY)).withQueryParam("q", containing(fragment));
    }

    static String records(String... rows) {
        return "{\"totalSize\":" + rows.length + ",\"done\":true,\"records\":[" + String.join(",", rows) + "]}";
    }

    /** An ERP export page with no further page. */
    void erpPage(String path, String... items) {
        erp.stubFor(get(urlPathEqualTo("/erp/v1" + path))
                .willReturn(okJson("{\"items\":[" + String.join(",", items) + "],\"nextCursor\":null}")));
    }

    void erpOne(String path, String item) {
        erp.stubFor(get(urlPathEqualTo("/erp/v1" + path)).willReturn(okJson(item)));
    }

    /** Writes succeed and echo the records they set (CompositeEcho). */
    MappingBuilder compositeWrite() {
        return patch(urlPathMatching("/services/data/v66.0/composite/sobjects.*"));
    }

    static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder echo() {
        return aResponse().withTransformers(CompositeEcho.NAME);
    }

    ReconRun reconcile(String... entities) {
        return runner.run(new ReconciliationRunner.Request(ReconRun.Trigger.OPERATOR, List.of(entities), true,
                "operator-7", "reconcile in an integration test")).orElseThrow();
    }

    Map<String, Object> diff(UUID runId) {
        return jdbc.sql("""
                SELECT id, entity, sf_id, erp_id, diff_type, field_group, details::text AS details, repair_action,
                       auto_repairable, status, repair_ref, verified_at
                  FROM recon.reconciliation_diff WHERE run_id = :run""").param("run", runId).query().singleRow();
    }

    String diffStatus(Object diffId) {
        return jdbc.sql("SELECT status FROM recon.reconciliation_diff WHERE id = :id").param("id", diffId)
                .query(String.class).single();
    }

    /** A sync record that last changed two hours ago (settled for the in-flight rule). */
    void settledRecord(String entity, String sfId, String erpId) {
        jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, updated_at)
                VALUES (:id, :entity, :sf, :erp, 'ACTIVE', '{}', now() - interval '2 hours')""")
                .param("id", UUID.randomUUID()).param("entity", entity).param("sf", sfId).param("erp", erpId)
                .update();
    }
}
