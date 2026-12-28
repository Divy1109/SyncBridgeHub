package dev.syncbridge.ops.application;

import dev.syncbridge.ops.domain.OpsRole;
import dev.syncbridge.platform.api.AuditActor;
import org.jspecify.annotations.Nullable;

/**
 * Who is calling (ADR-0010 §2–§4): the role comes from the verified token, the actor (Salesforce user ID and
 * username) is asserted by Apex in {@code X-SB-Actor-*} headers and recorded as such.
 */
public record Caller(OpsRole role, String subject, @Nullable String actorId, @Nullable String actorName,
                     @Nullable String issuer) {

    public Caller(OpsRole role, String subject, @Nullable String actorId, @Nullable String actorName) {
        this(role, subject, actorId, actorName, null);
    }

    /** The idempotency and rate-limit principal: token subject plus asserted actor. */
    public String principal() {
        return subject + "/" + (actorId == null ? "-" : actorId);
    }

    public AuditActor auditActor() {
        return new AuditActor("USER", actorId == null ? subject : actorId, actorName == null ? subject : actorName,
                role.name(), issuer);
    }
}
