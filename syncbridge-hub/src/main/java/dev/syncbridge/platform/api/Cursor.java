package dev.syncbridge.platform.api;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.jspecify.annotations.Nullable;

/**
 * The opaque list cursor of docs/11 §2.4: base64url of the last row's sort key and ID. A cursor that does not decode
 * is a {@code 400 validation-failed}.
 */
public record Cursor(String key, String id) {

    public String encode() {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((key + "\n" + id).getBytes(StandardCharsets.UTF_8));
    }

    public static @Nullable Cursor decode(@Nullable String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String s = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int nl = s.indexOf('\n');
            if (nl < 0) {
                throw new IllegalArgumentException("cursor is not valid");
            }
            return new Cursor(s.substring(0, nl), s.substring(nl + 1));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("cursor is not valid");
        }
    }
}
