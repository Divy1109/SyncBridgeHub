package dev.syncbridge.sfwriter.port;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One Composite Collections call (docs/12 §2.6) for up to 200 records of one sObject, {@code allOrNone: false}. Returns
 * one result per record in request order. A failure of the whole call (timeout, 5xx, limit, auth) throws
 * {@code SyncBridgeException} with its catalogue code. Implemented by the Salesforce adapter.
 */
public interface SalesforceWriteGateway {

    record RecordWrite(String recordKey, Map<String, @Nullable Object> fields) {
    }

    record RecordResult(String recordKey, boolean success, @Nullable String errorCode, @Nullable String message) {
    }

    List<RecordResult> update(String sobject, List<RecordWrite> records, WriteLane lane);

    /** Upsert by {@code externalIdField}; each {@code recordKey} is that field's value (docs/12 §2.6). */
    List<RecordResult> upsert(String sobject, String externalIdField, List<RecordWrite> records, WriteLane lane);

    /** Lanes the API governor lets call now (ADR-0011); empty while writes are paused. */
    Set<WriteLane> openLanes();
}
