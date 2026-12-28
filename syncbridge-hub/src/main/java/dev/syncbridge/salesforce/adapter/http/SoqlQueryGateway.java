package dev.syncbridge.salesforce.adapter.http;

import dev.syncbridge.ingest.port.SalesforceQueries;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * {@link SalesforceQueries} over REST (INT-02: {@code GET /query?q=}, paging by {@code nextRecordsUrl}) and Bulk API
 * 2.0 (INT-03: {@code POST /jobs/query}, {@code GET /jobs/query/{id}}, CSV {@code /results} paged by
 * {@code Sforce-Locator}). Each request is one governor token on the lane asked for (Bulk on BACKFILL).
 */
public class SoqlQueryGateway implements SalesforceQueries, dev.syncbridge.recon.port.SalesforceRecords {

    /** The governor's lanes; the port's own {@code Lane} names the three a read may use. */
    private static final class SfLane {
        static final dev.syncbridge.salesforce.domain.Lane LIVE = dev.syncbridge.salesforce.domain.Lane.LIVE;
        static final dev.syncbridge.salesforce.domain.Lane REPAIR = dev.syncbridge.salesforce.domain.Lane.REPAIR;
        static final dev.syncbridge.salesforce.domain.Lane BACKFILL = dev.syncbridge.salesforce.domain.Lane.BACKFILL;
    }

    private final SalesforceRestClient rest;
    private final String dataPrefix;

    public SoqlQueryGateway(SalesforceRestClient rest, String apiVersion) {
        this.rest = rest;
        this.dataPrefix = "/services/data/" + apiVersion;
    }

    @Override
    public long count(String soql, SalesforceQueries.Lane lane) {
        JsonNode body = require(rest.get("/query?q=" + encode(soql), lane(lane)).body());
        return body.path("totalSize").asLong();
    }

    @Override
    public Page query(String soql, @Nullable String next, SalesforceQueries.Lane lane) {
        return query(soql, next, lane(lane));
    }

    /** WF-11 reads: every page of {@code soql} on the REPAIR lane (ADR-0011), one token per page. */
    @Override
    public List<Map<String, @Nullable String>> queryAll(String soql) {
        List<Map<String, @Nullable String>> rows = new ArrayList<>();
        String next = null;
        do {
            Page p = query(soql, next, SfLane.REPAIR);
            rows.addAll(p.rows());
            next = p.next();
        } while (next != null);
        return rows;
    }

    private Page query(String soql, @Nullable String next, dev.syncbridge.salesforce.domain.Lane lane) {
        String path = next == null ? "/query?q=" + encode(soql)
                : next.startsWith(dataPrefix) ? next.substring(dataPrefix.length()) : next;
        return page(rest.get(path, lane).body());
    }

    private Page page(@Nullable JsonNode response) {
        JsonNode body = require(response);
        List<Map<String, @Nullable String>> rows = new ArrayList<>();
        for (JsonNode record : body.path("records")) {
            Map<String, @Nullable String> row = new LinkedHashMap<>();
            flatten("", record, row);
            rows.add(row);
        }
        boolean done = body.path("done").asBoolean(true);
        String nextUrl = body.path("nextRecordsUrl").asString(null);
        return new Page(rows, done || nextUrl == null || nextUrl.isBlank() ? null : nextUrl);
    }

    @Override
    public String startBulk(String soql) {
        JsonNode body = require(rest.send("POST", "/jobs/query",
                Map.of("operation", "query", "query", soql, "contentType", "CSV", "columnDelimiter", "COMMA",
                        "lineEnding", "LF"), SfLane.BACKFILL).body());
        String id = body.path("id").asString(null);
        if (id == null || id.isBlank()) {
            throw new SyncBridgeException(ErrorCode.SF_VALIDATION, "Bulk API 2.0 job created without an id");
        }
        return id;
    }

    @Override
    public BulkState bulkState(String jobId) {
        String state = require(rest.get("/jobs/query/" + jobId, SfLane.BACKFILL).body()).path("state").asString("");
        return switch (state) {
            case "JobComplete" -> BulkState.COMPLETE;
            case "Failed", "Aborted" -> BulkState.FAILED;
            default -> BulkState.IN_PROGRESS;
        };
    }

    @Override
    public Page bulkResults(String jobId, @Nullable String locator, int maxRecords) {
        String path = "/jobs/query/" + jobId + "/results?maxRecords=" + maxRecords
                + (locator == null ? "" : "&locator=" + encode(locator));
        SalesforceRestClient.Text t = rest.getText(path, SfLane.BACKFILL);
        String next = t.headers().firstValue("Sforce-Locator").orElse(null);
        return new Page(Csv.parse(t.body()), next == null || next.isBlank() || next.equals("null") ? null : next);
    }

    private static dev.syncbridge.salesforce.domain.Lane lane(SalesforceQueries.Lane lane) {
        return switch (lane) {
            case LIVE -> SfLane.LIVE;
            case REPAIR -> SfLane.REPAIR;
            case BACKFILL -> SfLane.BACKFILL;
        };
    }

    /** Relationship objects become dotted keys ({@code Account.Name}); {@code attributes} and sub-queries are left out. */
    private static void flatten(String prefix, JsonNode record, Map<String, @Nullable String> row) {
        for (Map.Entry<String, JsonNode> f : record.properties()) {
            if (f.getKey().equals("attributes")) {
                continue;
            }
            JsonNode v = f.getValue();
            if (v.isObject()) {
                if (!v.has("records")) {
                    flatten(prefix + f.getKey() + ".", v, row);
                }
                continue;
            }
            row.put(prefix + f.getKey(), v.isNull() || v.isMissingNode() ? null
                    : v.isNumber() ? v.decimalValue().toPlainString() : v.asString());
        }
    }

    private static JsonNode require(@Nullable JsonNode body) {
        if (body == null) {
            throw new SyncBridgeException(ErrorCode.SF_VALIDATION, "Salesforce answered a query without a body");
        }
        return body;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** RFC 4180 CSV with a header row, as Bulk API 2.0 writes it; an empty field is null. */
    static final class Csv {

        private Csv() {
        }

        static List<Map<String, @Nullable String>> parse(String text) {
            List<List<String>> lines = records(text);
            List<Map<String, @Nullable String>> rows = new ArrayList<>();
            if (lines.isEmpty()) {
                return rows;
            }
            List<String> header = lines.getFirst();
            for (List<String> line : lines.subList(1, lines.size())) {
                Map<String, @Nullable String> row = new LinkedHashMap<>();
                for (int i = 0; i < header.size(); i++) {
                    String v = i < line.size() ? line.get(i) : "";
                    row.put(header.get(i), v.isEmpty() ? null : v);
                }
                rows.add(row);
            }
            return rows;
        }

        private static List<List<String>> records(String text) {
            List<List<String>> out = new ArrayList<>();
            List<String> fields = new ArrayList<>();
            StringBuilder f = new StringBuilder();
            boolean quoted = false;
            boolean any = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        f.append('"');
                        i++;
                    } else if (c == '"') {
                        quoted = false;
                    } else {
                        f.append(c);
                    }
                } else if (c == '"') {
                    quoted = true;
                    any = true;
                } else if (c == ',') {
                    fields.add(f.toString());
                    f.setLength(0);
                    any = true;
                } else if (c == '\n' || c == '\r') {
                    if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    if (any || !f.isEmpty()) {
                        fields.add(f.toString());
                        out.add(fields);
                    }
                    fields = new ArrayList<>();
                    f.setLength(0);
                    any = false;
                } else {
                    f.append(c);
                    any = true;
                }
            }
            if (any || !f.isEmpty()) {
                fields.add(f.toString());
                out.add(fields);
            }
            return out;
        }
    }
}
