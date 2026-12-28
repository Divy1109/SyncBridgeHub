package dev.syncbridge.platform.adapter.persistence;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps a row of an ops read query to a JSON-ready map (docs/11 §4 field names): {@code snake_case} columns become
 * {@code camelCase} keys, timestamps {@link java.time.Instant}, {@code json}/{@code jsonb} parsed trees, arrays lists,
 * UUIDs strings and {@code bytea} base64. The column aliases of the query are the response field names.
 */
final class ReadRows implements RowMapper<Map<String, Object>> {

    private final JsonMapper json;

    ReadRows(JsonMapper json) {
        this.json = json;
    }

    @Override
    public Map<String, Object> mapRow(ResultSet rs, int rowNum) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            String type = md.getColumnTypeName(i);
            Object v;
            if ("json".equals(type) || "jsonb".equals(type)) {
                String text = rs.getString(i);
                v = text == null ? null : json.readValue(text, Object.class);
            } else if ("timestamptz".equals(type) || "timestamp".equals(type)) {
                OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
                v = t == null ? null : t.toInstant();
            } else {
                v = rs.getObject(i);
                if (v instanceof Array a) {
                    v = Arrays.asList((Object[]) a.getArray());
                } else if (v instanceof UUID u) {
                    v = u.toString();
                } else if (v instanceof byte[] b) {
                    v = Base64.getEncoder().encodeToString(b);
                } else if (v instanceof Timestamp ts) {
                    v = ts.toInstant();
                }
            }
            row.put(camel(md.getColumnLabel(i)), v);
        }
        return row;
    }

    static String camel(String label) {
        if (!label.contains("_")) {
            return label;
        }
        StringBuilder b = new StringBuilder(label.length());
        boolean up = false;
        for (char c : label.toCharArray()) {
            if (c == '_') {
                up = true;
            } else {
                b.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return b.toString();
    }
}
