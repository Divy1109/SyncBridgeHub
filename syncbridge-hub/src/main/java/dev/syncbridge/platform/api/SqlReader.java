package dev.syncbridge.platform.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Runs a module's own read query and returns its rows as JSON-ready maps for the ops-api (docs/11 §4): column
 * aliases in {@code snake_case} become {@code camelCase} keys, timestamps {@link java.time.Instant}, {@code jsonb}
 * parsed trees, arrays lists, UUIDs strings and {@code bytea} base64. Used only by {@code adapter.persistence}
 * classes, which own the SQL (ADR-0018 rule 4); named parameters only.
 */
public interface SqlReader {

    Query sql(String sql);

    /** A query being bound. */
    interface Query {

        Query param(String name, @Nullable Object value);

        Query params(Map<String, ?> params);

        List<Map<String, Object>> list();

        Map<String, Object> single();

        Optional<Map<String, Object>> optional();
    }
}
