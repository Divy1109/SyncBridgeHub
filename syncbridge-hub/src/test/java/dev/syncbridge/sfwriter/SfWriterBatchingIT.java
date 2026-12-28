package dev.syncbridge.sfwriter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.fixtures.CompositeEcho;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** FR-25 batching and FR-27 coalescing of WF-08. */
class SfWriterBatchingIT extends AbstractWriterIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @BeforeEach
    void echo() {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
    }

    private static String opportunity(int n) {
        return "006J00000%09dAAA".formatted(n);
    }

    private List<JsonNode> calls() {
        return sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE))).stream().map(LoggedRequest::getBodyAsString)
                .map(JSON::readTree).toList();
    }

    @Test
    void oneHundredFiftyWritesGoInOneCompositeCall() { // TS-010, FR-25 AC1
        for (int i = 1; i <= 150; i++) {
            enqueue("Opportunity", opportunity(i), Map.of("SB_Sync_Status__c", "SYNCED"), "w" + i);
        }

        assertThat(writer.pollOnce()).isEqualTo(150);

        assertThat(calls()).hasSize(1);
        assertThat(calls().getFirst().path("records").size()).isEqualTo(150);
        assertThat(calls().getFirst().path("allOrNone").asBoolean(true)).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request WHERE status = 'SUCCEEDED'")
                .query(Long.class).single()).isEqualTo(150);
        assertThat(writer.pollOnce()).isZero();
    }

    @Test
    void moreThanTwoHundredWritesSplitAtTheCompositeLimit() { // FR-25, docs/19 writer.batch-max 200
        for (int i = 1; i <= 230; i++) {
            enqueue("Opportunity", opportunity(i), Map.of("SB_Sync_Status__c", "SYNCED"), "w" + i);
        }

        assertThat(writer.pollOnce()).isEqualTo(200);
        assertThat(writer.pollOnce()).isEqualTo(30);

        assertThat(calls()).extracting(c -> c.path("records").size()).containsExactly(200, 30);
    }

    @Test
    void fiveUpdatesToOneRecordBecomeOneRequestWithMergedFields() { // TS-011, FR-27 AC
        String opp = opportunity(7);
        long first = enqueue("Opportunity", opp, fields("SB_Sync_Status__c", "PENDING", "SB_Sync_Message__c",
                "queued"), "u1");
        long[] ids = {
            enqueue("Opportunity", opp, fields("SB_Sync_Status__c", "SYNCED"), "u2"),
            enqueue("Opportunity", opp, fields("SB_ERP_Order_Id__c", "SO-000123"), "u3"),
            enqueue("Opportunity", opp, fields("SB_Sync_Message__c", null), "u4"),
            enqueue("Opportunity", opp, fields("SB_Sync_Status__c", "NEEDS_ATTENTION"), "u5")};

        assertThat(ids).containsOnly(first);
        assertThat(writer.pollOnce()).isEqualTo(1);

        assertThat(calls()).hasSize(1);
        JsonNode record = calls().getFirst().path("records").get(0);
        assertThat(calls().getFirst().path("records").size()).isEqualTo(1);
        assertThat(record.path("SB_Sync_Status__c").asString()).as("newer values win").isEqualTo("NEEDS_ATTENTION");
        assertThat(record.path("SB_ERP_Order_Id__c").asString()).isEqualTo("SO-000123");
        assertThat(record.has("SB_Sync_Message__c") && record.path("SB_Sync_Message__c").isNull())
                .as("a newer null clears the field").isTrue();
        assertThat(outcomes.all()).extracting(o -> o.origin().ref()).containsExactlyInAnyOrder("u1", "u2", "u3",
                "u4", "u5");
    }

    private static Map<String, @Nullable Object> fields(Object... kv) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
