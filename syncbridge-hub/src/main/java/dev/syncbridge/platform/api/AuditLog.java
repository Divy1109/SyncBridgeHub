package dev.syncbridge.platform.api;

/**
 * Append-only audit (FR-36, INV-11). Joins the caller's transaction (level 12 of the lock order, docs/13 §2.2), so
 * an action and its audit row commit together.
 */
public interface AuditLog {

    void append(AuditEntry entry);
}
