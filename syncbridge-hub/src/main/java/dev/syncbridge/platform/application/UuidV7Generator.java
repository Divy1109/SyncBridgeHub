package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.UuidV7;
import java.security.SecureRandom;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class UuidV7Generator implements IdGenerator {

    private final ClockPort clock;
    private final SecureRandom random = new SecureRandom();

    UuidV7Generator(ClockPort clock) {
        this.clock = clock;
    }

    @Override
    public UUID newId() {
        return UuidV7.of(clock.now().toEpochMilli(), random);
    }
}
