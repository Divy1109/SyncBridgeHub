package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.platform.domain.UuidV7;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7Test {

    @Test
    void idsAreVersionSevenAndSortByCreationTime() {
        Random random = new Random(42); // seed printed by name: 42
        UUID earlier = UuidV7.of(1_765_532_460_000L, random);
        UUID later = UuidV7.of(1_765_532_460_001L, random);
        assertThat(earlier.version()).isEqualTo(7);
        assertThat(earlier.variant()).isEqualTo(2);
        assertThat(earlier.toString().compareTo(later.toString())).isNegative();
    }
}
