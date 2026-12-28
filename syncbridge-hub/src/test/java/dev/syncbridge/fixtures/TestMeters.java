package dev.syncbridge.fixtures;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.step.StepMeterRegistry;

/**
 * Reads meters in tests. The hub's composite registry also holds the CloudWatch step registry, whose counters read 0
 * until a step has passed and whose allow-list (docs/16 §3.1) leaves a no-op gauge for every other name. A composite
 * gauge answers from whichever child comes first, so counters and gauges are both read from a cumulative child.
 */
public final class TestMeters {

    private TestMeters() {
    }

    public static void attach(MeterRegistry meters) {
        if (meters instanceof CompositeMeterRegistry c && c.getRegistries().isEmpty()) {
            c.add(new SimpleMeterRegistry());
        }
    }

    public static double count(MeterRegistry meters, String name, String... tags) {
        Counter c = cumulative(meters).find(name).tags(tags).counter();
        return c == null ? 0 : c.count();
    }

    private static MeterRegistry cumulative(MeterRegistry meters) {
        if (meters instanceof CompositeMeterRegistry c) {
            for (MeterRegistry child : c.getRegistries()) {
                if (!(child instanceof StepMeterRegistry) && !(child instanceof CompositeMeterRegistry)) {
                    return child;
                }
            }
        }
        return meters;
    }

    public static double gauge(MeterRegistry meters, String name) {
        Gauge g = cumulative(meters).find(name).gauge();
        return g == null ? Double.NaN : g.value();
    }
}
