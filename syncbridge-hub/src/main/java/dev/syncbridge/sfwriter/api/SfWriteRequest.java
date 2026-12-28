package dev.syncbridge.sfwriter.api;

import dev.syncbridge.sfwriter.port.WriteLane;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A request to set field values on one Salesforce record: by ID ({@code UPDATE}), or by the value of an external ID
 * field ({@code UPSERT}, {@code externalIdField} set and {@code recordKey} its value; Product2 and PricebookEntry,
 * T-5.3). Values are absolute, so a resend after an unknown outcome is harmless; a {@code null} value clears the field.
 */
public record SfWriteRequest(String sobject, String recordKey, Map<String, @Nullable Object> fields, WriteLane lane,
                             WriteOrigin origin, UUID correlationId, @Nullable String externalIdField) {

    public static final Set<String> SOBJECTS = Set.of("Account", "Opportunity", "Product2", "PricebookEntry");

    public SfWriteRequest(String sobject, String recordKey, Map<String, @Nullable Object> fields, WriteLane lane,
                          WriteOrigin origin, UUID correlationId) {
        this(sobject, recordKey, fields, lane, origin, correlationId, null);
    }

    /** An upsert of the record whose {@code externalIdField} equals {@code externalId}. */
    public static SfWriteRequest upsert(String sobject, String externalIdField, String externalId,
                                        Map<String, @Nullable Object> fields, WriteLane lane, WriteOrigin origin,
                                        UUID correlationId) {
        return new SfWriteRequest(sobject, externalId, fields, lane, origin, correlationId, externalIdField);
    }

    public boolean isUpsert() {
        return externalIdField != null;
    }

    public SfWriteRequest {
        if (externalIdField != null && !externalIdField.matches("[A-Za-z][A-Za-z0-9_]*__c")) {
            throw new IllegalArgumentException("Not a custom external ID field: " + externalIdField);
        }
        if (!SOBJECTS.contains(sobject)) {
            throw new IllegalArgumentException("Unsupported sObject " + sobject);
        }
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("A write needs at least one field");
        }
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
