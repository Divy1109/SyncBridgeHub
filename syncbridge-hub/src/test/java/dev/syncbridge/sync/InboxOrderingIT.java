package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.sync.domain.GroupHash;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** CR-02 per-record ordering across workers, FR-10 stale events, BR-09 deletes (WF-02). */
class InboxOrderingIT extends AbstractInboxIT {

    private static final Instant T = Instant.parse("2026-12-12T09:00:00Z");

    @Test
    void eventsOfOneRecordApplyInIdOrderAcrossFourWorkers() { // CR-02, NFR-03
        List<String> keys = List.of(Northwind.ACCOUNT_NORTHWIND, Northwind.ACCOUNT_CONTOSO, Northwind.ACCOUNT_FABRIKAM);
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            for (String key : keys) {
                ids.add(store(AccountEvent.rename("ord-" + key + "-" + i, key, T.plusSeconds(i), key + " name " + i)));
            }
        }

        processor.start();

        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql(
                "SELECT count(*) FROM messaging.inbox_event WHERE status = 'PROCESSED'").query(Long.class).single() == 90);
        for (String key : keys) {
            List<Long> byProcessingOrder = jdbc.sql("""
                    SELECT id FROM messaging.inbox_event WHERE entity_id = :k ORDER BY processed_at, id""")
                    .param("k", key).query(Long.class).list();
            assertThat(byProcessingOrder).isSorted();
            String lastHash = jdbc.sql("""
                    SELECT group_state -> 'name' -> 'sf' ->> 'hash' FROM sync.sync_record WHERE sf_id = :k""")
                    .param("k", key).query(String.class).single();
            assertThat(lastHash).isEqualTo(GroupHash.ofName(key + " name 30"));
            assertThat(recordVersion(key)).isEqualTo(29); // inserted once, updated 29 times
        }
        assertThat(ids).hasSize(90);
    }

    @Test
    void olderCommitArrivingAfterANewerOneIsStale() { // FR-10
        long newer = store(AccountEvent.rename("stale-1", Northwind.ACCOUNT_NORTHWIND, T.plusSeconds(60), "Newer"));
        long older = store(AccountEvent.rename("stale-2", Northwind.ACCOUNT_NORTHWIND, T, "Older"));

        processor.start();

        await().until(() -> status(older).equals("STALE"));
        assertThat(status(newer)).isEqualTo("PROCESSED");
        assertThat(note(older)).startsWith("stale: commit 2026-12-12T09:00:00Z");
        assertThat(jdbc.sql("""
                SELECT group_state -> 'name' -> 'sf' ->> 'hash' FROM sync.sync_record WHERE sf_id = :k""")
                .param("k", Northwind.ACCOUNT_NORTHWIND).query(String.class).single())
                .isEqualTo(GroupHash.ofName("Newer"));
    }

    @Test
    void salesforceDeleteMarksTheRecordAndDeletesNothing() { // BR-09
        store(AccountEvent.rename("del-1", Northwind.ACCOUNT_NORTHWIND, T, "Northwind Traders"));
        long delete = store(new AccountEvent("del-2", Northwind.ACCOUNT_NORTHWIND, "DELETE", T.plusSeconds(5),
                Northwind.USER_SUBMITTER, UI_ORIGIN, null, null, null, List.of()));

        processor.start();

        await().until(() -> status(delete).equals("PROCESSED"));
        assertThat(jdbc.sql("SELECT status FROM sync.sync_record WHERE sf_id = :k")
                .param("k", Northwind.ACCOUNT_NORTHWIND).query(String.class).single()).isEqualTo("SF_DELETED");
    }

    @Test
    void pausedFlowClaimsNothing() { // FR-33 flow switch inbox-processing
        pauseInboxFlow();
        long id = store(AccountEvent.rename("pause-1", Northwind.ACCOUNT_NORTHWIND, T, "Paused"));

        assertThat(processor.pollOnce("test-worker")).isZero();
        assertThat(status(id)).isEqualTo("RECEIVED");
    }
}
