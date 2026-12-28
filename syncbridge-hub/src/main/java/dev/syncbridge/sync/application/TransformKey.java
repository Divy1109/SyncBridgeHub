package dev.syncbridge.sync.application;

/** Registry key of docs/12 §5: {@code (source, entity, schemaVersion)}. */
public record TransformKey(String source, String entity, int schemaVersion) {
}
