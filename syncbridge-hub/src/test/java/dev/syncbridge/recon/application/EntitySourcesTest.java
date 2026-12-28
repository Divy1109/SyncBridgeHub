package dev.syncbridge.recon.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EntitySourcesTest {

    private static final Instant NOW = Instant.parse("2026-12-17T09:00:00Z");

    @Test
    void anOrderStatusRepairAlsoRefreshesTheOpportunitysLastSyncTime() { // FC-45
        SfWriteRequest w = EntitySources.of("opportunity").repairWrite("erp_status", "006J000000NwTrAIAV", "SO-000123",
                Map.of("erp_order_id", "SO-000123", "erp_order_status", "SHIPPED"),
                new WriteOrigin(WriteOrigin.Kind.RECON, "recon:test", true), UUID.randomUUID(),
                new EntitySource.RepairSettings(null, false, NOW));

        assertThat(w).isNotNull();
        assertThat(w.fields()).containsEntry("SB_ERP_Order_Status__c", "SHIPPED")
                .containsEntry("SB_Last_Synced_At__c", NOW.toString());
    }
}
