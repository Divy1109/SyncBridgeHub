package dev.syncbridge.ops.domain;

import java.util.Arrays;
import java.util.Optional;

/** The three ops-api roles (docs/05 §3.3) and the token {@code sub} that grants each (ADR-0010). */
public enum OpsRole {
    SB_VIEWER("sb-viewer"),
    SB_OPERATOR("sb-operator"),
    SB_ADMIN("sb-admin");

    private final String subject;

    OpsRole(String subject) {
        this.subject = subject;
    }

    public String subject() {
        return subject;
    }

    /** Spring Security authority, e.g. {@code ROLE_SB_ADMIN}. */
    public String authority() {
        return "ROLE_" + name();
    }

    public static Optional<OpsRole> ofSubject(String sub) {
        return Arrays.stream(values()).filter(r -> r.subject.equals(sub)).findFirst();
    }
}
