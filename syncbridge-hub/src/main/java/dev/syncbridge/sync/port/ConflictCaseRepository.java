package dev.syncbridge.sync.port;

import dev.syncbridge.sync.domain.ConflictCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-07 access. The {@code ForUpdate} reads take lock level 5 (docs/13 §2.2), after the sync record (4). */
public interface ConflictCaseRepository {

    Optional<ConflictCase> findOpenForUpdate(UUID syncRecordId, ConflictCase.Type type, @Nullable String fieldGroup);

    Optional<ConflictCase> findForUpdate(UUID id);

    Optional<ConflictCase> find(UUID id);

    /** Oldest first (RB-13); {@code status} null lists all. */
    List<ConflictCase> list(ConflictCase.@Nullable Status status, int limit);

    /** False when another transaction opened the same case first ({@code ux_conflict_open}). */
    boolean insert(ConflictCase c);

    /** Stores the latest values of an open case if its version is still {@code c.version()}. */
    boolean updateValues(ConflictCase c);

    /** Closes a case (RESOLVED, DISMISSED or SUPERSEDED) if its version is still {@code expectedVersion}. */
    boolean close(UUID id, long expectedVersion, ConflictCase.Status status, ConflictCase.@Nullable Choice choice,
                  java.util.@Nullable Map<String, @Nullable String> resolvedValues, @Nullable String reason,
                  @Nullable String resolvedBy, Instant at);

    long countOpen();
}
