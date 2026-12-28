package dev.syncbridge.sfwriter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SfWriterRetryIT extends AbstractWriterIT {

    static final String OPP = "006J000000NwTrAIAV";

    @Test
    void lockErrorIsRetried() { // TS-117, FC-17, FR-25
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).inScenario("lock").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withTransformers(CompositeEcho.NAME)
                        .withTransformerParameter("fail", Map.of(OPP, "UNABLE_TO_LOCK_ROW")))
                .willSetStateTo("unlocked"));
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).inScenario("lock").whenScenarioStateIs("unlocked")
                .willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
        long id = enqueue("Opportunity", OPP, Map.of("SB_Sync_Status__c", "SYNCED"), "locked");

        writer.pollOnce();

        assertThat(row(id)).containsEntry("status", "PENDING").containsEntry("attempts", 1)
                .containsEntry("sf_error_code", "UNABLE_TO_LOCK_ROW");
        assertThat(jdbc.sql("""
                SELECT next_attempt_at - updated_at BETWEEN interval '4.9 seconds' AND interval '5.1 seconds'
                  FROM sfwriter.sf_write_request WHERE id = :id""").param("id", id).query(Boolean.class).single())
                .as("first back-off 5 s").isTrue();
        assertThat(outcomes.all()).as("the origin hears only the final result").isEmpty();

        jdbc.sql("UPDATE sfwriter.sf_write_request SET next_attempt_at = now() WHERE id = :id").param("id", id)
                .update();
        assertThat(writer.pollOnce()).isEqualTo(1);

        assertThat(row(id)).containsEntry("status", "SUCCEEDED").containsEntry("attempts", 1);
        assertThat(outcomes.all()).singleElement().extracting(SfWriteOutcome::status)
                .isEqualTo(SfWriteOutcome.Status.SUCCEEDED);
        sf.verify(2, patchRequestedFor(urlEqualTo(COMPOSITE)));
    }
}
