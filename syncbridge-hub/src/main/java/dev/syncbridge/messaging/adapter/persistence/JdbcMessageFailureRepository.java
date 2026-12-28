package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.port.MessageFailureRepository;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ENT-13 inserts. */
@Repository
class JdbcMessageFailureRepository implements MessageFailureRepository {

    private final JdbcClient jdbc;

    JdbcMessageFailureRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(String kind, String sourceRef, int attempt, String errorClass, String errorCode,
                       @Nullable String message, @Nullable String exceptionType, @Nullable UUID correlationId) {
        jdbc.sql("""
                INSERT INTO messaging.message_failure (source_kind, source_ref, attempt, error_class, error_code,
                       error_message, exception_type, correlation_id)
                VALUES (:kind, :ref, :attempt, :class, :code, :message, :type, :corr)""")
                .param("kind", kind).param("ref", sourceRef).param("attempt", attempt).param("class", errorClass)
                .param("code", errorCode).param("message", message).param("type", exceptionType)
                .param("corr", correlationId)
                .update();
    }
}
