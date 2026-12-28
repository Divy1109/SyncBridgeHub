package dev.syncbridge.platform.domain;

import java.util.UUID;
import java.util.random.RandomGenerator;

/** UUID version 7 (RFC 9562): 48-bit Unix milliseconds, then random bits; values sort by creation time (docs/10 §1). */
public final class UuidV7 {

    private UuidV7() {
    }

    public static UUID of(long epochMillis, RandomGenerator random) {
        long msb = (epochMillis & 0xFFFF_FFFF_FFFFL) << 16;
        msb |= 0x7000L; // version 7
        msb |= random.nextLong() & 0x0FFFL;
        long lsb = random.nextLong();
        lsb = (lsb & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L; // IETF variant
        return new UUID(msb, lsb);
    }
}
