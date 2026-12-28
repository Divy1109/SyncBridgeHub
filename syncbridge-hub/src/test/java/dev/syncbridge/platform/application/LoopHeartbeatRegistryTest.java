package dev.syncbridge.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.MutableClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** ALR-16 (docs/16 §6, RB-05): the heartbeat gauge reports the stalest loop. */
class LoopHeartbeatRegistryTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-15T10:00:00Z"));
    private final LoopHeartbeatRegistry registry = new LoopHeartbeatRegistry(clock);

    @Test
    void reportsZeroUntilALoopHasBeaten() {
        assertThat(registry.maxAgeSeconds()).isZero();
    }

    @Test // FC-36: a stopped or hung loop shows as the gauge's age
    void reportsTheAgeOfTheStalestLoop() {
        registry.beat("inbox#0");
        clock.advance(Duration.ofSeconds(150));
        registry.beat("sf-writer");
        clock.advance(Duration.ofSeconds(5));

        assertThat(registry.maxAgeSeconds()).isEqualTo(155);
        assertThat(registry.ages()).containsEntry("inbox#0", 155L).containsEntry("sf-writer", 5L);
    }

    @Test // FC-36: an error inside a tick is not a stalled loop
    void aTickThatThrowsStillBeatsSoOnlyAStoppedLoopAges() {
        registry.beat("relay");
        clock.advance(Duration.ofSeconds(90));
        Runnable failing = registry.beating("relay", () -> {
            throw new IllegalStateException("poll failed");
        });

        assertThatThrownBy(failing::run).isInstanceOf(IllegalStateException.class);
        assertThat(registry.maxAgeSeconds()).isZero();
    }
}
