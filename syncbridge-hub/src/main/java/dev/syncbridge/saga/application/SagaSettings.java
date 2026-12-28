package dev.syncbridge.saga.application;

import java.time.Duration;

/** {@code stepDeadline}: how long a step may wait for its outcome before WF-14 takes over (docs/13 WF-03). */
public record SagaSettings(Duration stepDeadline) {
}
