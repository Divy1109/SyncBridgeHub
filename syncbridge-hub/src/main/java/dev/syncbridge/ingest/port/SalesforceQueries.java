package dev.syncbridge.ingest.port;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * SOQL reads for backfill and gap fetches (WF-09; INT-02 REST query, INT-03 Bulk API 2.0 query). Implemented by the
 * Salesforce adapter; every call takes governor tokens on the lane named (ADR-0011). Rows come back flattened, each
 * value as text (REST JSON and Bulk CSV alike), relationship fields not used.
 */
public interface SalesforceQueries {

    /** LIVE: CDC gap fetches; REPAIR: operator resyncs (API-07); BACKFILL: WF-07 runs. */
    enum Lane { LIVE, REPAIR, BACKFILL }

    enum BulkState { IN_PROGRESS, COMPLETE, FAILED }

    /** One page of rows and where the next starts (REST {@code nextRecordsUrl}, Bulk {@code Sforce-Locator}). */
    record Page(List<Map<String, @Nullable String>> rows, @Nullable String next) {

        public Page {
            rows = List.copyOf(rows);
        }
    }

    /** {@code SELECT COUNT() …}: the query's {@code totalSize}. */
    long count(String soql, Lane lane);

    /** First REST page ({@code next} null) or the page at {@code next}. */
    Page query(String soql, @Nullable String next, Lane lane);

    /** Creates a Bulk API 2.0 query job; returns its ID. */
    String startBulk(String soql);

    BulkState bulkState(String jobId);

    /** One results chunk of a completed job ({@code locator} null for the first). */
    Page bulkResults(String jobId, @Nullable String locator, int maxRecords);
}
