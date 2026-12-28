package dev.syncbridge.platform.adapter.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.CannotSerializeTransactionException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;

/** docs/13 §3.1: database failures that are RETRYABLE reach callers as typed exceptions. */
class PostgresSqlStateTranslatorTest {

    @Test
    void retryableSqlStatesBecomeTypedExceptionsAndOthersFallThrough() {
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("lock", "55P03")))
                .isInstanceOf(CannotAcquireLockException.class);
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("ser", "40001")))
                .isInstanceOf(CannotSerializeTransactionException.class);
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("dl", "40P01")))
                .isInstanceOf(DeadlockLoserDataAccessException.class);
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("t", "57014")))
                .isInstanceOf(QueryTimeoutException.class);
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("conn", "08006")))
                .isInstanceOf(TransientDataAccessResourceException.class);
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("dup", "23505"))).isNull();
        assertThat(PostgresSqlStateTranslator.translate("q", null, new SQLException("none"))).isNull();
    }
}
