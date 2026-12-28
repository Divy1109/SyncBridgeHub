package dev.syncbridge.messaging.api;

/** ENT-12 {@code destination}: QUE-01 for commands; QUE-03 only for DLQ replays of ERP events (ADR-0003). */
public enum Destination {
    ERP_COMMANDS, ERP_EVENTS
}
