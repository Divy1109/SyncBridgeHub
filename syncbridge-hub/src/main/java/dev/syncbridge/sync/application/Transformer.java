package dev.syncbridge.sync.application;

import dev.syncbridge.sync.domain.InboundEvent;

/**
 * Turns one inbound event into its canonical form (docs/12 §5). Throws {@code ValidationException} for required
 * fields and business rules; never calls another system.
 */
public interface Transformer<T> {

    TransformKey key();

    T transform(InboundEvent event);
}
