package dev.syncbridge.recon.application;

import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * The repair of {@code MISSING_SAGA} (FR-34): the Opportunity, its Account and lines are read from Salesforce and
 * stored as the {@code ORDER_SUBMITTED} event the kill switch suppressed, with the snapshot the Apex publisher would
 * have sent (docs/12 §4.4). The saga then starts on the normal path; the saga's business key makes a second start a
 * duplicate (BR-01).
 */
class MissedOrders {

    private final JsonMapper json;
    private final String corporateCurrency;

    MissedOrders(JsonMapper json, String corporateCurrency) {
        this.json = json;
        this.corporateCurrency = corporateCurrency;
    }

    NewInboxEvent event(String opportunityId, UUID diffId, UUID correlationId, Instant now, SideReader read) {
        List<Map<String, @Nullable String>> opp = read.soql("SELECT Id, Name, CloseDate, Amount, AccountId,"
                + " Account.Name, Account.ShippingStreet, Account.ShippingCity, Account.ShippingStateCode,"
                + " Account.ShippingPostalCode, Account.ShippingCountryCode, LastModifiedById" // codes: FC-51
                + (read.multiCurrency() ? ", CurrencyIsoCode" : "") + " FROM Opportunity WHERE Id = "
                + SideReader.id(opportunityId));
        if (opp.isEmpty()) {
            throw new SyncBridgeException(ErrorCode.SF_NOT_FOUND, "Opportunity " + opportunityId + " not found");
        }
        Map<String, @Nullable String> o = opp.getFirst();
        String currency = read.multiCurrency() ? Objects.requireNonNullElse(o.get("CurrencyIsoCode"), corporateCurrency)
                : corporateCurrency;
        List<Map<String, @Nullable String>> lines = read.soql("SELECT Id, Quantity, UnitPrice, Product2.ProductCode,"
                + " Product2.SB_ERP_Product_Id__c FROM OpportunityLineItem WHERE OpportunityId = "
                + SideReader.id(opportunityId) + " ORDER BY SortOrder, Id");

        Map<String, @Nullable Object> opportunity = new LinkedHashMap<>();
        opportunity.put("id", o.get("Id"));
        opportunity.put("name", o.get("Name"));
        opportunity.put("closeDate", o.get("CloseDate"));
        opportunity.put("currencyIsoCode", currency);
        opportunity.put("amountMinor", longOrNull(EntitySource.minor(o.get("Amount"), currency)));
        Map<String, @Nullable Object> address = new LinkedHashMap<>();
        address.put("street", o.get("Account.ShippingStreet"));
        address.put("city", o.get("Account.ShippingCity"));
        address.put("state", o.get("Account.ShippingStateCode"));
        address.put("postalCode", o.get("Account.ShippingPostalCode"));
        address.put("country", o.get("Account.ShippingCountryCode"));
        Map<String, @Nullable Object> account = new LinkedHashMap<>();
        account.put("id", o.get("AccountId"));
        account.put("name", o.get("Account.Name"));
        account.put("shippingAddress", address);
        List<Map<String, @Nullable Object>> items = new java.util.ArrayList<>();
        int lineNo = 0;
        for (Map<String, @Nullable String> l : lines) {
            Map<String, @Nullable Object> item = new LinkedHashMap<>();
            item.put("lineNo", ++lineNo);
            item.put("productCode", l.get("Product2.ProductCode"));
            item.put("erpProductId", l.get("Product2.SB_ERP_Product_Id__c"));
            item.put("quantity", l.get("Quantity") == null ? null
                    : new BigDecimal(l.get("Quantity")).stripTrailingZeros().longValueExact());
            item.put("unitPriceMinor", longOrNull(EntitySource.minor(l.get("UnitPrice"), currency)));
            items.add(item);
        }
        Map<String, @Nullable Object> snapshot = new LinkedHashMap<>();
        snapshot.put("opportunity", opportunity);
        snapshot.put("account", account);
        snapshot.put("lines", items);
        snapshot.put("submittedBy", o.get("LastModifiedById"));
        snapshot.put("submittedAt", now.toString());

        Map<String, @Nullable Object> payload = new LinkedHashMap<>();
        payload.put("Opportunity_Id__c", opportunityId);
        payload.put("Correlation_Id__c", correlationId.toString());
        payload.put("Schema_Version__c", 1.0);
        payload.put("Snapshot_Json__c", json.writeValueAsString(snapshot));
        return new NewInboxEvent(InboxSource.SF_PLATFORM_EVENT, "recon:" + diffId, null, null, "opportunity",
                opportunityId, "ORDER_SUBMITTED", now, null, o.get("LastModifiedById"), null, List.of(),
                "SB_Order_Submitted__e-v1", json.writeValueAsString(payload), correlationId, InboxStatus.RECEIVED,
                null, "reconciliation repair of a missed order (FR-34)");
    }

    private static @Nullable Object longOrNull(@Nullable String minor) {
        if (minor == null) {
            return null;
        }
        try {
            return Long.parseLong(minor);
        } catch (NumberFormatException e) {
            return minor; // more decimals than the currency allows: the order validation rejects it (BR-02)
        }
    }
}
