package dev.syncbridge.platform.api;

import org.jspecify.annotations.Nullable;

/** {@code ?limit=} (1–100, default 50) and {@code ?cursor=} of docs/11 §2.4. */
public record PageRequest(int limit, @Nullable Cursor cursor) {

    public PageRequest {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
    }

    public static PageRequest of(@Nullable Integer limit, @Nullable String cursor) {
        return new PageRequest(limit == null ? 50 : limit, Cursor.decode(cursor));
    }

    /** Rows to fetch: one more than the page, to know whether there is a next page. */
    public int fetch() {
        return limit + 1;
    }
}
