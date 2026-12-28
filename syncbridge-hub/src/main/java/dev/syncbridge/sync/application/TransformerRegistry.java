package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.ValidationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Registry/Factory of transformers by {@code (source, entity, schemaVersion)} (docs/12 §5, brief §2.7). Adding an entity
 * means adding transformers here plus field policies and mapping config (NFR-16).
 */
@Component
public class TransformerRegistry {

    private final Map<TransformKey, Transformer<?>> transformers = new HashMap<>();

    public TransformerRegistry(List<Transformer<?>> all) {
        for (Transformer<?> t : all) {
            if (transformers.putIfAbsent(t.key(), t) != null) {
                throw new IllegalStateException("two transformers for " + t.key());
            }
        }
    }

    /** The transformer for {@code key}; an unknown key is {@code UNKNOWN_SCHEMA_VERSION} ({@code PERMANENT}). */
    public Transformer<?> forKey(TransformKey key) {
        Transformer<?> t = transformers.get(key);
        if (t == null) {
            throw ValidationException.of(ErrorCode.UNKNOWN_SCHEMA_VERSION, "schemaVersion",
                    "no transformer for " + key.source() + "/" + key.entity() + " v" + key.schemaVersion());
        }
        return t;
    }
}
