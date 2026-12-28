package dev.syncbridge.platform.port;

import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Persistence of ENT-19. */
public interface OpsCommandRepository {

    /** A stored key. */
    record Stored(String endpoint, byte[] requestHash, String status, @Nullable Integer responseStatus,
                  @Nullable String responseBody) {
    }

    /** Inserts the key, or takes over an expired row; false when a live row exists (after waiting for its lock). */
    boolean insertOrRenewExpired(String principal, UUID key, String endpoint, byte[] requestHash);

    Optional<Stored> find(String principal, UUID key);

    void complete(String principal, UUID key, int status, String body);

    int deleteExpired();

    void deleteInProgress(String principal, UUID key);
}
