package dev.syncbridge.platform.adapter.persistence;

import java.sql.SQLException;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.CannotSerializeTransactionException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.stereotype.Component;

/**
 * Maps the PostgreSQL SQLSTATEs that docs/13 §3.1 classifies as {@code RETRYABLE} to Spring's typed exceptions, so
 * callers can classify without JDBC types (ADR-0018): {@code 55P03} lock timeout → {@link CannotAcquireLockException},
 * {@code 40001} → {@link CannotSerializeTransactionException}, {@code 40P01} → {@link DeadlockLoserDataAccessException},
 * {@code 57014} statement timeout → {@link QueryTimeoutException}, class {@code 08} → transient resource failure.
 * Anything else falls through to the template's own translator.
 */
@Component
class PostgresSqlStateTranslator implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof JdbcTemplate template) {
            SQLExceptionTranslator fallback = template.getExceptionTranslator();
            template.setExceptionTranslator((task, sql, ex) -> {
                DataAccessException mapped = translate(task, sql, ex);
                return mapped != null ? mapped : fallback.translate(task, sql, ex);
            });
        }
        return bean;
    }

    static @Nullable DataAccessException translate(String task, @Nullable String sql, SQLException ex) {
        String state = ex.getSQLState();
        if (state == null) {
            return null;
        }
        String msg = task + ": " + ex.getMessage();
        return switch (state) {
            case "55P03" -> new CannotAcquireLockException(msg, ex);
            case "40001" -> new CannotSerializeTransactionException(msg, ex);
            case "40P01" -> new DeadlockLoserDataAccessException(msg, ex);
            case "57014" -> new QueryTimeoutException(msg, ex);
            default -> state.startsWith("08") ? new TransientDataAccessResourceException(msg, ex) : null;
        };
    }
}
