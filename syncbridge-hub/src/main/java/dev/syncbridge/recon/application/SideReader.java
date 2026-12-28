package dev.syncbridge.recon.application;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.recon.port.SalesforceRecords;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads of both systems for WF-11 with the page retry of WF-11 (3 attempts on retryable errors). Counts the Salesforce
 * requests it makes ({@code api_calls_used}). Keys and IDs are checked before they enter SOQL.
 */
class SideReader {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9:_-]{1,64}");
    private static final Pattern SF_ID = Pattern.compile("[A-Za-z0-9]{15}([A-Za-z0-9]{3})?");
    private static final int IN_CHUNK = 100;

    private final SalesforceRecords sf;
    private final ErpExports erp;
    private final int attempts;
    private final boolean multiCurrency;
    private final AtomicInteger sfCalls = new AtomicInteger();

    SideReader(SalesforceRecords sf, ErpExports erp, int attempts, boolean multiCurrency) {
        this.sf = sf;
        this.erp = erp;
        this.attempts = attempts;
        this.multiCurrency = multiCurrency;
    }

    int salesforceCalls() {
        return sfCalls.get();
    }

    boolean multiCurrency() {
        return multiCurrency;
    }

    /** Salesforce rows of {@code src} changed since {@code since} (all linked rows when null). */
    List<Map<String, @Nullable String>> sfChanged(EntitySource src, @Nullable Instant since) {
        return soql(src.select(multiCurrency) + (since == null ? "" : " AND SystemModstamp >= " + literal(since))
                + " ORDER BY Id");
    }

    List<Map<String, @Nullable String>> sfByKeys(EntitySource src, Collection<String> keys) {
        List<Map<String, @Nullable String>> rows = new ArrayList<>();
        List<String> all = new ArrayList<>(keys);
        for (int i = 0; i < all.size(); i += IN_CHUNK) {
            rows.addAll(soql(src.select(multiCurrency) + " AND " + src.keyField() + " IN ("
                    + String.join(", ", all.subList(i, Math.min(all.size(), i + IN_CHUNK)).stream()
                    .map(SideReader::quoted).toList()) + ")"));
        }
        return rows;
    }

    Optional<Map<String, @Nullable String>> sfByKey(EntitySource src, String key) {
        return sfByKeys(src, List.of(key)).stream().findFirst();
    }

    /** Every page of ERP items of {@code src} changed since {@code since}. */
    List<Map<String, @Nullable String>> erpChanged(EntitySource src, @Nullable Instant since, int pageSize) {
        List<Map<String, @Nullable String>> items = new ArrayList<>();
        String cursor = null;
        do {
            String c = cursor;
            ErpExports.Page page = retry(() -> erp.page(src.erpKind(), since, c, pageSize));
            items.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor != null);
        return items;
    }

    Optional<Map<String, @Nullable String>> erpByKey(EntitySource src, String key) {
        if (!KEY.matcher(key).matches()) {
            return Optional.empty();
        }
        return retry(() -> erp.one(src.erpKind(), key));
    }

    List<Map<String, @Nullable String>> soql(String soql) {
        return retry(() -> {
            sfCalls.incrementAndGet();
            return sf.queryAll(soql);
        });
    }

    static String id(String sfId) {
        if (!SF_ID.matcher(sfId).matches()) {
            throw new IllegalArgumentException("not a Salesforce ID: " + sfId);
        }
        return "'" + sfId + "'";
    }

    static String literal(Instant i) {
        return i.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String quoted(String key) {
        if (!KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("not an ERP key: " + key);
        }
        return "'" + key + "'";
    }

    private <T> T retry(Supplier<T> read) {
        for (int attempt = 1; ; attempt++) {
            try {
                return read.get();
            } catch (SyncBridgeException e) {
                if (attempt >= attempts || !e.code().errorClass().retryable()) {
                    throw e;
                }
            }
        }
    }
}
