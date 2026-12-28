package dev.syncbridge.platform.port;

import dev.syncbridge.platform.api.AuditEntry;

/** Persistence of ENT-18 (insert only). */
public interface AuditRepository {

    void insert(AuditEntry entry);
}
