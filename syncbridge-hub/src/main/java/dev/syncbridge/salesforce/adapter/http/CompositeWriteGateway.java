package dev.syncbridge.salesforce.adapter.http;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway;
import dev.syncbridge.salesforce.port.ApiGovernor;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * {@link SalesforceWriteGateway} over {@code PATCH /composite/sobjects} (Composite Collections, ≤ 200 records,
 * {@code allOrNone: false}; docs/12 §2.6). One governed call per batch.
 */
public class CompositeWriteGateway implements SalesforceWriteGateway {

    static final int MAX_RECORDS = 200;
    private final SalesforceRestClient rest;
    private final ApiGovernor governor;

    public CompositeWriteGateway(SalesforceRestClient rest, ApiGovernor governor) {
        this.rest = rest;
        this.governor = governor;
    }

    @Override
    public Set<WriteLane> openLanes() {
        Set<WriteLane> open = EnumSet.noneOf(WriteLane.class);
        governor.openLanes().forEach(l -> open.add(WriteLane.valueOf(l.name())));
        return open;
    }

    @Override
    public List<RecordResult> update(String sobject, List<RecordWrite> records, WriteLane lane) {
        return send(sobject, "id", "/composite/sobjects", records, lane);
    }

    /** {@code PATCH /composite/sobjects/{sObject}/{externalIdField}}: insert or update by external ID. */
    @Override
    public List<RecordResult> upsert(String sobject, String externalIdField, List<RecordWrite> records,
                                     WriteLane lane) {
        return send(sobject, externalIdField, "/composite/sobjects/" + sobject + "/" + externalIdField, records, lane);
    }

    private List<RecordResult> send(String sobject, String keyField, String path, List<RecordWrite> records,
                                    WriteLane lane) {
        if (records.isEmpty() || records.size() > MAX_RECORDS) {
            throw new IllegalArgumentException("Composite Collections takes 1–200 records, not " + records.size());
        }
        List<Map<String, @Nullable Object>> body = new ArrayList<>();
        for (RecordWrite w : records) {
            Map<String, @Nullable Object> r = new LinkedHashMap<>();
            r.put("attributes", Map.of("type", sobject));
            r.put(keyField, w.recordKey());
            r.putAll(w.fields());
            body.add(r);
        }
        SalesforceRestClient.Response response = rest.send("PATCH", path,
                Map.of("allOrNone", false, "records", body), Lane.valueOf(lane.name()));
        JsonNode results = response.body();
        if (results == null || !results.isArray() || results.size() != records.size()) {
            throw new SyncBridgeException(ErrorCode.SF_5XX, "Composite answer has "
                    + (results == null ? "no body" : results.size() + " results") + " for " + records.size()
                    + " records");
        }
        List<RecordResult> out = new ArrayList<>();
        for (int i = 0; i < records.size(); i++) {
            JsonNode r = results.get(i);
            if (r.path("success").asBoolean(false)) {
                out.add(new RecordResult(records.get(i).recordKey(), true, null, null));
            } else {
                JsonNode e = r.path("errors").path(0);
                out.add(new RecordResult(records.get(i).recordKey(), false, e.path("statusCode").asString("UNKNOWN"),
                        e.path("message").asString("")));
            }
        }
        return out;
    }
}
