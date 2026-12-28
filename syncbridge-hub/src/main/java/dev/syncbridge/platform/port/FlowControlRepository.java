package dev.syncbridge.platform.port;

import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Persistence of ENT-17. */
public interface FlowControlRepository {

    List<FlowState> findAll();

    Optional<FlowState> find(FlowId flow);

    /** Version-checked update; returns the new row or empty when the version did not match. */
    Optional<FlowState> update(FlowId flow, boolean running, @Nullable String reason, String changedBy, long expectedVersion);
}
