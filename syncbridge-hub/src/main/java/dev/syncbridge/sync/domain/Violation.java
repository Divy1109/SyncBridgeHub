package dev.syncbridge.sync.domain;

import dev.syncbridge.platform.domain.ErrorCode;

/** One reason an inbound change cannot be applied; {@code field} uses the canonical path, e.g. {@code lines[1].productId}. */
public record Violation(ErrorCode code, String field, String message) {

    @Override
    public String toString() {
        return field + ": " + message;
    }
}
