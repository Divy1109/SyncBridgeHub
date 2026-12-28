package dev.syncbridge.messaging.api;

import org.jspecify.annotations.Nullable;

/** API-01: visible messages on the ERP queues ({@code GetQueueAttributes}, cached 30 s); null when unknown. */
public interface QueueDepths {

    record Depths(@Nullable Long erpCommandsVisible, @Nullable Long erpEventsVisible) {
    }

    Depths visible();
}
