package dev.syncbridge.platform.api;

import org.jspecify.annotations.Nullable;

/**
 * Who did something (ENT-18). For users the ID and name are asserted by Salesforce headers and the role comes from
 * the verified JWT (ADR-0010, FR-36).
 */
public record AuditActor(String type, @Nullable String id, @Nullable String name, @Nullable String role,
                         @Nullable String issuer) {

    public AuditActor(String type, @Nullable String id, @Nullable String name, @Nullable String role) {
        this(type, id, name, role, null);
    }

    public static AuditActor system(String component) {
        return new AuditActor("SYSTEM", component, component, null);
    }

    public static AuditActor user(String id, String name, String role) {
        return new AuditActor("USER", id, name, role);
    }
}
