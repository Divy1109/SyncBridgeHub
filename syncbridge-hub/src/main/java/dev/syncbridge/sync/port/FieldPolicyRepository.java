package dev.syncbridge.sync.port;

import dev.syncbridge.sync.domain.FieldPolicy;
import java.util.List;
import java.util.Optional;

/** ENT-06 access. */
public interface FieldPolicyRepository {

    List<FieldPolicy> findAll();

    /** Version-checked update; returns the stored row, or empty when {@code expectedVersion} no longer matches. */
    Optional<FieldPolicy> update(FieldPolicy changed, long expectedVersion, String updatedBy);
}
