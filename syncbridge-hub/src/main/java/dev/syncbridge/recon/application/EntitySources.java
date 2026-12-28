package dev.syncbridge.recon.application;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.WriteLane;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The four entities WF-11 compares in v1, with the field groups of the ENT-06 policy seed. */
final class EntitySources {

    static final String ACCOUNT = "account";
    static final String PRODUCT = "product";
    static final String PRICE = "price";
    static final String OPPORTUNITY = "opportunity";

    static final List<String> ALL = List.of(ACCOUNT, PRODUCT, PRICE, OPPORTUNITY);

    private EntitySources() {
    }

    static EntitySource of(String entity) {
        return switch (entity) {
            case ACCOUNT -> new Accounts();
            case PRODUCT -> new Products();
            case PRICE -> new Prices();
            case OPPORTUNITY -> new Opportunities();
            default -> throw new IllegalArgumentException("not reconciled: " + entity);
        };
    }

    /** Account ↔ customer: {@code name} (Salesforce-owned) and {@code shipping_address} (two-way). */
    static final class Accounts extends EntitySource {

        @Override
        String entity() {
            return ACCOUNT;
        }

        @Override
        List<String> groups() {
            return List.of("name", "shipping_address");
        }

        @Override
        ErpExports.Kind erpKind() {
            return ErpExports.Kind.CUSTOMERS;
        }

        @Override
        String sobject() {
            return "Account";
        }

        @Override
        String keyField() {
            return "SB_ERP_Customer_Id__c";
        }

        @Override
        String select(boolean multiCurrency) {
            // FC-51: with state and country picklists, ShippingState/ShippingCountry hold names; the hub keeps codes
            return "SELECT Id, Name, ShippingStreet, ShippingCity, ShippingStateCode, ShippingPostalCode,"
                    + " ShippingCountryCode,"
                    + " SB_ERP_Customer_Id__c, SystemModstamp FROM Account WHERE SB_ERP_Customer_Id__c != null";
        }

        @Override
        String erpKey(Map<String, @Nullable String> item) {
            return item.get("id");
        }

        @Override
        @Nullable String sfIdOf(Map<String, @Nullable String> erpItem) {
            return erpItem.get("externalRef");
        }

        @Override
        Map<String, @Nullable String> sfValues(String group, Map<String, @Nullable String> r) {
            return group.equals("name") ? values("name", r.get("Name"))
                    : values("street", r.get("ShippingStreet"), "city", r.get("ShippingCity"), "state",
                    r.get("ShippingStateCode"), "postal_code", r.get("ShippingPostalCode"), "country",
                    r.get("ShippingCountryCode"));
        }

        @Override
        Map<String, @Nullable String> erpValues(String group, Map<String, @Nullable String> i) {
            return group.equals("name") ? values("name", i.get("name"))
                    : values("street", i.get("shippingAddress.street"), "city", i.get("shippingAddress.city"),
                    "state", i.get("shippingAddress.state"), "postal_code", i.get("shippingAddress.postalCode"),
                    "country", i.get("shippingAddress.country"));
        }

        @Override
        String sfInboxEntity() {
            return "account";
        }

        @Override
        String erpInboxEntity() {
            return "customer";
        }

        @Override
        @Nullable String writeKey(@Nullable String sfId, String erpKey) {
            return sfId;
        }

        @Override
        @Nullable SfWriteRequest repairWrite(String group, @Nullable String sfId, String erpKey,
                                             Map<String, @Nullable String> v, WriteOrigin origin, UUID corr,
                                             RepairSettings s) {
            return null; // name is Salesforce-owned; the address goes through the conflict path (FC-35)
        }
    }

    /** Product2 ↔ product: {@code core} (ERP-owned). */
    static final class Products extends EntitySource {

        @Override
        String entity() {
            return PRODUCT;
        }

        @Override
        List<String> groups() {
            return List.of("core");
        }

        @Override
        ErpExports.Kind erpKind() {
            return ErpExports.Kind.PRODUCTS;
        }

        @Override
        String sobject() {
            return "Product2";
        }

        @Override
        String keyField() {
            return "SB_ERP_Product_Id__c";
        }

        @Override
        String select(boolean multiCurrency) {
            return "SELECT Id, ProductCode, Name, IsActive, SB_ERP_Product_Id__c, SystemModstamp FROM Product2"
                    + " WHERE SB_ERP_Product_Id__c != null";
        }

        @Override
        String erpKey(Map<String, @Nullable String> item) {
            return item.get("id");
        }

        @Override
        Map<String, @Nullable String> sfValues(String group, Map<String, @Nullable String> r) {
            return values("sku", r.get("ProductCode"), "name", r.get("Name"), "active", r.get("IsActive"));
        }

        @Override
        Map<String, @Nullable String> erpValues(String group, Map<String, @Nullable String> i) {
            return values("sku", i.get("sku"), "name", i.get("name"), "active", i.get("active"));
        }

        @Override
        String sfInboxEntity() {
            return "product";
        }

        @Override
        String erpInboxEntity() {
            return "product";
        }

        @Override
        SfWriteRequest repairWrite(String group, @Nullable String sfId, String erpKey, Map<String, @Nullable String> v,
                                   WriteOrigin origin, UUID corr, RepairSettings s) {
            Map<String, @Nullable Object> f = new LinkedHashMap<>();
            f.put("ProductCode", v.get("sku"));
            f.put("Name", v.get("name"));
            f.put("IsActive", Boolean.parseBoolean(v.get("active")));
            return SfWriteRequest.upsert("Product2", keyField(), erpKey, f, WriteLane.REPAIR, origin, corr);
        }
    }

    /** PricebookEntry ↔ price: {@code list_price} (ERP-owned); the key is {@code <productId>:<currency>}. */
    static final class Prices extends EntitySource {

        @Override
        String entity() {
            return PRICE;
        }

        @Override
        List<String> groups() {
            return List.of("list_price");
        }

        @Override
        ErpExports.Kind erpKind() {
            return ErpExports.Kind.PRICES;
        }

        @Override
        String sobject() {
            return "PricebookEntry";
        }

        @Override
        String keyField() {
            return "SB_ERP_Price_Key__c";
        }

        @Override
        String select(boolean multiCurrency) {
            return "SELECT Id, UnitPrice, SB_ERP_Price_Key__c, SystemModstamp" + (multiCurrency ? ", CurrencyIsoCode" : "")
                    + " FROM PricebookEntry WHERE SB_ERP_Price_Key__c != null";
        }

        @Override
        String erpKey(Map<String, @Nullable String> item) {
            return item.get("productId") + ":" + item.get("currency");
        }

        @Override
        Map<String, @Nullable String> sfValues(String group, Map<String, @Nullable String> r) {
            String key = r.get(keyField());
            String currency = r.containsKey("CurrencyIsoCode") ? r.get("CurrencyIsoCode")
                    : key == null || key.indexOf(':') < 0 ? null : key.substring(key.indexOf(':') + 1);
            return values("currency", currency, "list_price_minor", minor(r.get("UnitPrice"), currency));
        }

        @Override
        Map<String, @Nullable String> erpValues(String group, Map<String, @Nullable String> i) {
            return values("currency", i.get("currency"), "list_price_minor", i.get("listPriceMinor"));
        }

        @Override
        String sfInboxEntity() {
            return "price";
        }

        @Override
        String erpInboxEntity() {
            return "price";
        }

        @Override
        SfWriteRequest repairWrite(String group, @Nullable String sfId, String erpKey, Map<String, @Nullable String> v,
                                   WriteOrigin origin, UUID corr, RepairSettings s) {
            String currency = java.util.Objects.requireNonNull(v.get("currency"), "currency");
            Map<String, @Nullable Object> f = new LinkedHashMap<>();
            f.put("UnitPrice", major(java.util.Objects.requireNonNull(v.get("list_price_minor")), currency));
            f.put("IsActive", true);
            if (sfId == null) { // the entry does not exist yet: the insert fields of ErpPriceHandler
                if (s.standardPricebookId() == null || s.standardPricebookId().isBlank()) {
                    throw new SyncBridgeException(ErrorCode.MAPPING_MISSING,
                            "syncbridge.sync.standard-pricebook-id is not set");
                }
                f.put("Product2", Map.of("SB_ERP_Product_Id__c", erpKey.substring(0, erpKey.indexOf(':'))));
                f.put("Pricebook2Id", s.standardPricebookId());
                if (s.multiCurrency()) {
                    f.put("CurrencyIsoCode", currency);
                }
            }
            return SfWriteRequest.upsert("PricebookEntry", keyField(), erpKey, f, WriteLane.REPAIR, origin, corr);
        }
    }

    /** Opportunity ↔ sales order: {@code erp_status} (ERP-owned order ID and status). */
    static final class Opportunities extends EntitySource {

        @Override
        String entity() {
            return OPPORTUNITY;
        }

        @Override
        List<String> groups() {
            return List.of("erp_status");
        }

        @Override
        ErpExports.Kind erpKind() {
            return ErpExports.Kind.ORDERS;
        }

        @Override
        String sobject() {
            return "Opportunity";
        }

        @Override
        String keyField() {
            return "SB_ERP_Order_Id__c";
        }

        @Override
        String select(boolean multiCurrency) {
            return "SELECT Id, SB_ERP_Order_Id__c, SB_ERP_Order_Status__c, SystemModstamp FROM Opportunity"
                    + " WHERE SB_ERP_Order_Id__c != null";
        }

        @Override
        String erpKey(Map<String, @Nullable String> item) {
            return item.get("id");
        }

        @Override
        @Nullable String sfIdOf(Map<String, @Nullable String> erpItem) {
            return erpItem.get("externalRef");
        }

        @Override
        Map<String, @Nullable String> sfValues(String group, Map<String, @Nullable String> r) {
            return values("erp_order_id", r.get("SB_ERP_Order_Id__c"), "erp_order_status",
                    r.get("SB_ERP_Order_Status__c"));
        }

        @Override
        Map<String, @Nullable String> erpValues(String group, Map<String, @Nullable String> i) {
            return values("erp_order_id", i.get("id"), "erp_order_status", i.get("status"));
        }

        @Override
        String sfInboxEntity() {
            return "opportunity";
        }

        @Override
        String erpInboxEntity() {
            return "sales_order";
        }

        @Override
        @Nullable String writeKey(@Nullable String sfId, String erpKey) {
            return sfId;
        }

        @Override
        @Nullable SfWriteRequest repairWrite(String group, @Nullable String sfId, String erpKey,
                                             Map<String, @Nullable String> v, WriteOrigin origin, UUID corr,
                                             RepairSettings s) {
            if (sfId == null) {
                return null;
            }
            Map<String, @Nullable Object> f = new LinkedHashMap<>();
            f.put("SB_ERP_Order_Id__c", v.get("erp_order_id"));
            f.put("SB_ERP_Order_Status__c", v.get("erp_order_status"));
            f.put("SB_Last_Synced_At__c", s.now().toString()); // FC-45
            return new SfWriteRequest("Opportunity", sfId, f, WriteLane.REPAIR, origin, corr);
        }
    }
}
