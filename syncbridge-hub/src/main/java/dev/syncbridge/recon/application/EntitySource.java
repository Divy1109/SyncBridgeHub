package dev.syncbridge.recon.application;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * How one entity is read from both systems and put into field-group values (docs/12 §2.4 canonical names). The
 * Salesforce record carries the ERP key in an external ID field, which is how the two sides are paired.
 */
abstract class EntitySource {

    private static final DateTimeFormatter SF_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");

    /** ENT-05 entity name. */
    abstract String entity();

    abstract List<String> groups();

    abstract ErpExports.Kind erpKind();

    /** Salesforce object, as the writer names it. */
    abstract String sobject();

    /** The Salesforce field holding the ERP key. */
    abstract String keyField();

    /** {@code SELECT … FROM … WHERE <key field> != null}; callers append conditions with {@code AND}. */
    abstract String select(boolean multiCurrency);

    abstract String erpKey(Map<String, @Nullable String> item);

    abstract Map<String, @Nullable String> sfValues(String group, Map<String, @Nullable String> row);

    abstract Map<String, @Nullable String> erpValues(String group, Map<String, @Nullable String> item);

    /** The Salesforce record ID the ERP item names, when it names one (ERP {@code externalRef}). */
    @Nullable String sfIdOf(Map<String, @Nullable String> erpItem) {
        return null;
    }

    /** ENT-01 entity names of each side's inbox events (in-flight exclusion, RC-07). */
    abstract String sfInboxEntity();

    abstract String erpInboxEntity();

    /** The writer's record key for this record: the ERP key for upserts, else the Salesforce ID. */
    @Nullable String writeKey(@Nullable String sfId, String erpKey) {
        return erpKey;
    }

    /**
     * The write that sets Salesforce to the ERP's values of {@code group} (FR-30, REPAIR lane), or null when this group
     * is not written to Salesforce.
     */
    abstract @Nullable SfWriteRequest repairWrite(String group, @Nullable String sfId, String erpKey,
                                                  Map<String, @Nullable String> erpValues, WriteOrigin origin,
                                                  UUID correlationId, RepairSettings settings);

    record RepairSettings(@Nullable String standardPricebookId, boolean multiCurrency, java.time.Instant now) {
    }

    static @Nullable Instant timestamp(@Nullable String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            return OffsetDateTime.parse(s, SF_TS).toInstant();
        }
    }

    static Map<String, @Nullable String> values(Object... kv) {
        Map<String, @Nullable String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], (String) kv[i + 1]);
        }
        return m;
    }

    /** {@code 12500.00} INR → {@code 1250000}; a value with more decimals than the currency allows stays as text. */
    static @Nullable String minor(@Nullable String amount, @Nullable String currency) {
        if (amount == null || currency == null) {
            return null;
        }
        int digits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        BigDecimal v = new BigDecimal(amount).movePointRight(digits).stripTrailingZeros();
        return v.scale() <= 0 ? v.toBigInteger().toString() : amount;
    }

    static BigDecimal major(String minor, String currency) {
        int digits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        return new BigDecimal(minor).movePointLeft(digits).setScale(digits);
    }
}
