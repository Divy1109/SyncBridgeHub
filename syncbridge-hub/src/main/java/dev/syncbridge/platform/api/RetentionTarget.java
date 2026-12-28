package dev.syncbridge.platform.api;

import java.util.List;

/**
 * The purge rules of one module (WF-17, docs/10 §8). Each module that owns purgeable tables implements this in its
 * persistence adapter, so only the owner deletes from its tables (ADR-0018); the platform's retention job calls every
 * implementation in turn.
 */
public interface RetentionTarget {

    /** The tables this module purges, schema-qualified, e.g. {@code messaging.inbox_event}. */
    List<String> tables();

    /**
     * Deletes at most {@code limit} purgeable rows of {@code table} in one statement (TX-13) as the retention role and
     * returns how many. Never deletes pending work: the rule is checked again on each row as it is deleted.
     */
    int purgeBatch(String table, int limit);

    /**
     * {@code DELETE} of at most {@code :limit} rows matching {@code condition}, oldest IDs first; the condition is
     * repeated on the delete itself so a row that changed after the select is kept.
     */
    static String batchDelete(String table, String condition) {
        return "DELETE FROM " + table + " WHERE id IN (SELECT id FROM " + table + " WHERE (" + condition
                + ") ORDER BY id LIMIT :limit) AND (" + condition + ")";
    }
}
