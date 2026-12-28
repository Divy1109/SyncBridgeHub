package dev.syncbridge.load;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Measurements of one NT row (docs/17 §6), written to {@code target/load/<id>.json} and printed, for the evidence file.
 * Percentiles use the nearest-rank method on all samples; nothing is sampled or smoothed.
 */
final class LoadReport {

    private final String id;
    private final Map<String, Object> values = new LinkedHashMap<>();

    LoadReport(String id, String scenario) {
        this.id = id;
        values.put("id", id);
        values.put("scenario", scenario);
        values.put("machine", System.getProperty("os.name") + " " + System.getProperty("os.arch") + ", "
                + Runtime.getRuntime().availableProcessors() + " CPUs, JDK " + System.getProperty("java.version"));
    }

    LoadReport put(String key, Object value) {
        values.put(key, value);
        return this;
    }

    /** p50, p95, p99 and max of {@code samples} under {@code key}, in the samples' unit. */
    LoadReport distribution(String key, List<Double> samples) {
        List<Double> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("n", sorted.size());
        if (!sorted.isEmpty()) {
            d.put("p50", percentile(sorted, 50));
            d.put("p95", percentile(sorted, 95));
            d.put("p99", percentile(sorted, 99));
            d.put("max", sorted.getLast());
        }
        values.put(key, d);
        return this;
    }

    @SuppressWarnings("unchecked")
    double p95(String key) {
        return ((Number) ((Map<String, Object>) values.get(key)).get("p95")).doubleValue();
    }

    static double percentile(List<Double> sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return round(sorted.get(Math.max(0, rank - 1)));
    }

    static double round(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    void write() {
        try {
            Path dir = Path.of("target", "load");
            Files.createDirectories(dir);
            String json = JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(values);
            Files.writeString(dir.resolve(id + ".json"), json);
            System.out.println("LOAD " + id + " " + json.replace('\n', ' '));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
