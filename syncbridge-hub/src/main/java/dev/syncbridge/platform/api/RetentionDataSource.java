package dev.syncbridge.platform.api;

import javax.sql.DataSource;

/**
 * Connections as database role {@code syncbridge_retention} (SELECT and DELETE on purgeable tables only, ADR-0005),
 * used by {@link RetentionTarget} implementations. Not a {@link DataSource} bean itself, so the application's own
 * data source stays the only one.
 */
public record RetentionDataSource(DataSource dataSource) implements AutoCloseable {

    @Override
    public void close() throws Exception {
        if (dataSource instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }
}
