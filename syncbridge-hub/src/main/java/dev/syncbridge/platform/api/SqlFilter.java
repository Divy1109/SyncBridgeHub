package dev.syncbridge.platform.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Builds the {@code WHERE} clause of a filtered list query from optional filters, with named parameters only
 * (docs/18 §5). Conditions are fixed SQL text written by the caller; only values are bound.
 */
public final class SqlFilter {

    private final List<String> conditions = new ArrayList<>();
    private final Map<String, Object> params = new LinkedHashMap<>();

    /** Adds {@code condition} (which uses {@code :name}) when {@code value} is not null. */
    public SqlFilter when(@Nullable Object value, String name, String condition) {
        if (value != null) {
            conditions.add(condition);
            params.put(name, value);
        }
        return this;
    }

    /** Adds a condition without a parameter when {@code apply} is true. */
    public SqlFilter when(boolean apply, String condition) {
        if (apply) {
            conditions.add(condition);
        }
        return this;
    }

    /** Keyset paging: rows after the cursor in {@code (key DESC, id DESC)} or ascending order. */
    public SqlFilter after(@Nullable Cursor cursor, String keyExpr, String keyCast, String idExpr, String idCast,
                           boolean descending) {
        if (cursor != null) {
            conditions.add("(" + keyExpr + ", " + idExpr + ") " + (descending ? "<" : ">") + " (CAST(:ckey AS "
                    + keyCast + "), CAST(:cid AS " + idCast + "))");
            params.put("ckey", cursor.key());
            params.put("cid", cursor.id());
        }
        return this;
    }

    public SqlFilter param(String name, Object value) {
        params.put(name, value);
        return this;
    }

    public String where() {
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    /** Like {@link #where()} but for appending to an existing {@code WHERE}. */
    public String and() {
        return conditions.isEmpty() ? "" : " AND " + String.join(" AND ", conditions);
    }

    public Map<String, Object> params() {
        return params;
    }
}
