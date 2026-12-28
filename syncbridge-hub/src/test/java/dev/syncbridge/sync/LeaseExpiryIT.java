package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.messaging.api.InboxStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** FC-25: a worker paused past its lease cannot apply; the re-claiming worker applies once (RC-11). */
class LeaseExpiryIT extends AbstractInboxIT {

    @Autowired
    InboxClaimer claimer;

    @Test
    void expiredClaimCannotApply() { // TS-125, FC-25
        long id = store(AccountEvent.rename("lease-1", Northwind.ACCOUNT_NORTHWIND,
                Instant.parse("2026-12-12T09:00:00Z"), "Northwind Traders"));
        InboxClaim slow = claimer.claimHeads(EnumSet.of(InboxStatus.RECEIVED), 20, Duration.ofMillis(300), "worker-A")
                .getFirst();
        assertThat(claimer.claimHeads(EnumSet.of(InboxStatus.RECEIVED), 20, Duration.ofSeconds(60), "worker-B"))
                .as("a held lease is not claimable").isEmpty();

        await().until(() -> jdbc.sql("SELECT lease_until < now() FROM messaging.inbox_event WHERE id = :id")
                .param("id", id).query(Boolean.class).single()); // worker A is paused past its lease
        List<InboxClaim> reclaimed = claimer.claimHeads(EnumSet.of(InboxStatus.RECEIVED), 20, Duration.ofSeconds(60),
                "worker-B");
        assertThat(reclaimed).extracting(InboxClaim::id).containsExactly(id);

        assertThat(processor.process(slow)).as("A resumes while B holds the claim").isEmpty();
        assertThat(processor.process(reclaimed.getFirst())).contains(InboxStatus.PROCESSED);
        assertThat(processor.process(slow)).as("A resumes after B finished").isEqualTo(Optional.empty());

        assertThat(status(id)).isEqualTo("PROCESSED");
        assertThat(recordVersion(Northwind.ACCOUNT_NORTHWIND)).isZero(); // one effect: inserted once, never updated
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.message_failure").query(Long.class).single()).isZero();
    }
}
