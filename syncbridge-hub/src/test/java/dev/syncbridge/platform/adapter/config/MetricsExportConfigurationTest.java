package dev.syncbridge.platform.adapter.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** ADR-0014, docs/16 §3.1: only the allow-list leaves the process, with bounded tags, 30 series in all. */
class MetricsExportConfigurationTest {

    /** docs/16 §3.1 "Tags (series)": the tagged metrics and how many values their one kept tag takes. */
    private static final Map<String, Integer> TAGGED_SERIES = Map.of("syncbridge.listener.lag.seconds", 3,
            "syncbridge.inbox.processed", 4, "syncbridge.saga.completed", 3, "syncbridge.sf.api.calls", 3);

    @Test // FC-36, ADR-0014: 30 exported series
    void allowListStaysWithinThirtySeries() {
        Map<String, Set<String>> list = MetricsExportConfiguration.CLOUDWATCH_ALLOW_LIST;
        assertThat(list.entrySet().stream().filter(e -> !e.getValue().isEmpty()).map(Map.Entry::getKey))
                .containsExactlyInAnyOrderElementsOf(TAGGED_SERIES.keySet());
        assertThat(list.values()).allSatisfy(tags -> assertThat(tags).hasSizeLessThanOrEqualTo(1));
        int series = list.keySet().stream().mapToInt(name -> TAGGED_SERIES.getOrDefault(name, 1)).sum();
        assertThat(series).isEqualTo(30);
    }

    @Test
    void everyExportedMetricIsInTheDocumentedAllowList() throws IOException {
        String doc = Files.readString(Path.of("..", "docs", "16-OBSERVABILITY-AND-OPERATIONS.md"));
        String table = doc.substring(doc.indexOf("### 3.1"), doc.indexOf("### 3.2"));
        for (String name : MetricsExportConfiguration.CLOUDWATCH_ALLOW_LIST.keySet()) {
            assertThat(table).as(name).contains("`" + name + "`");
        }
    }

    @Test
    void meterOffTheListIsDeniedAndExtraTagsAreDropped() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().commonTags(List.of(Tag.of("environment", "demo")))
                .meterFilter(MetricsExportConfiguration.allowListFilter());

        registry.counter("syncbridge.erp.retries").increment();
        registry.counter("syncbridge.inbox.processed", "source", "SF_CDC", "outcome", "processed").increment();
        registry.counter("syncbridge.inbox.processed", "source", "ERP", "outcome", "processed").increment();

        assertThat(registry.find("syncbridge.erp.retries").counter()).isNull();
        var processed = registry.get("syncbridge.inbox.processed").counters();
        assertThat(processed).hasSize(1);
        var counter = processed.iterator().next();
        assertThat(counter.getId().getTags()).extracting(Tag::getKey).containsExactlyInAnyOrder("environment",
                "outcome");
        assertThat(counter.count()).isEqualTo(2.0); // both sources summed into the one exported series
    }
}
