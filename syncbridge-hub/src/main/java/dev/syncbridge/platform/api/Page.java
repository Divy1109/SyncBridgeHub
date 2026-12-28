package dev.syncbridge.platform.api;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** One page of a list endpoint: {@code { "items": [...], "nextCursor": "…" | null }} (docs/11 §2.4). */
public record Page(List<Map<String, Object>> items, @Nullable String nextCursor) {

    /**
     * Cuts {@code rows} (fetched with {@link PageRequest#fetch()}) to the page and builds the cursor from the last
     * item's {@code keyField} and {@code idField}.
     */
    public static Page of(List<Map<String, Object>> rows, PageRequest page, String keyField, String idField) {
        if (rows.size() <= page.limit()) {
            return new Page(rows, null);
        }
        List<Map<String, Object>> items = rows.subList(0, page.limit());
        Map<String, Object> last = items.getLast();
        return new Page(List.copyOf(items),
                new Cursor(String.valueOf(last.get(keyField)), String.valueOf(last.get(idField))).encode());
    }
}
