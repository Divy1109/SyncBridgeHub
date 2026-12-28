package dev.syncbridge.platform.api;

import java.time.Instant;

/** A held lease and its fencing epoch (ENT-03, RC-05). Writes that matter carry {@code epoch}. */
public record LeaseGrant(String leaseName, String holder, long epoch, Instant expiresAt) {
}
