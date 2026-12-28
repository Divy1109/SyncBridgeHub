package dev.syncbridge.sfwriter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.TestMeters;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SfWriterPartialFailureIT extends AbstractErpFailureIT {

    @Autowired
    FlowControl flows;
    @Autowired
    MeterRegistry meters;

    @Test
    void oneBadRecordFailsAlone() { // TS-116, FC-16, FR-25 AC2
        TestMeters.attach(meters);
        double failedBefore = TestMeters.count(meters, "syncbridge.sf.write.failed");
        String bad = opportunity(1);
        String good = opportunity(2);
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)
                .withTransformerParameter("fail", Map.of(bad, "FIELD_CUSTOM_VALIDATION_EXCEPTION"))));
        // hold the writer so both write-backs meet in one Composite call
        flows.change(FlowId.SF_WRITE, false, "batch the write-backs", AuditActor.system("test"),
                flows.get(FlowId.SF_WRITE).version());
        List<String> opportunities = storeOrders(2);
        assertThat(opportunities).containsExactly(bad, good);
        pumpUntil(() -> jdbc.sql("SELECT count(*) FROM saga.saga_step_log WHERE step = 'WRITE_BACK'")
                .query(Long.class).single() == 2);
        flows.change(FlowId.SF_WRITE, true, "release the batch", AuditActor.system("test"),
                flows.get(FlowId.SF_WRITE).version());

        pumpUntil(() -> sagas("COMPLETED") == 1 && sagas("NEEDS_ATTENTION") == 1);
        pumpUntil(() -> jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request WHERE status = 'PENDING'")
                .query(Long.class).single() == 0);

        assertThat(sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE))).stream()
                .map(r -> r.getBodyAsString()).filter(b -> b.contains("\"Opportunity\"")).findFirst().orElseThrow())
                .as("one Opportunity call carried both write-backs").contains(bad, good);
        assertThat(sagaStatus(good)).isEqualTo("COMPLETED");
        assertThat(sagaStatus(bad)).isEqualTo("NEEDS_ATTENTION");
        assertThat(jdbc.sql("""
                SELECT record_key || ':' || status || ':' || coalesce(sf_error_code, '-')
                  FROM sfwriter.sf_write_request WHERE fields->>'SB_ERP_Order_Id__c' IS NOT NULL ORDER BY record_key""")
                .query(String.class).list()).as("the write-back, then the needs-attention report, both refused")
                .containsExactly(bad + ":FAILED:FIELD_CUSTOM_VALIDATION_EXCEPTION",
                        bad + ":FAILED:FIELD_CUSTOM_VALIDATION_EXCEPTION", good + ":SUCCEEDED:-");
        assertThat(TestMeters.count(meters, "syncbridge.sf.write.failed") - failedBefore)
                .as("ALR-11 counter").isEqualTo(2);
    }
}
