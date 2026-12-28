package dev.syncbridge.fixtures;

/**
 * The synthetic "Northwind demo" data set of docs/17 §3. All IDs are fake (18-character Salesforce-style test IDs);
 * nothing comes from any real organisation.
 */
public final class Northwind {

    public static final String ACCOUNT_NORTHWIND = "001J000000NwTrAIAQ";
    public static final String ACCOUNT_CONTOSO = "001J000000CtPmAIAQ";
    public static final String ACCOUNT_FABRIKAM = "001J000000FbVlAIAQ";
    public static final String OPPORTUNITY_WORKED = "006J000000NwTrAIAV";
    public static final String USER_SUBMITTER = "005J0000004AbCdIAK";

    public static final String SKU_PUMP = "SKU-PUMP-100";
    public static final String SKU_VALVE = "SKU-VALVE-020";
    public static final String SKU_SEAL = "SKU-SEAL-005";
    public static final String ERP_PUMP = "P-000101";
    public static final String ERP_VALVE = "P-000102";
    public static final String ERP_SEAL = "P-000103";

    /** 10 × ₹12,500.00 + 4 × ₹1,800.00 = ₹1,32,200.00. */
    public static final long WORKED_TOTAL_MINOR = 13_220_000L;

    /** Snapshot JSON of the worked example, as {@code SB_Order_Submitted__e.Snapshot_Json__c} carries it (docs/12 §4.4). */
    public static final String WORKED_SNAPSHOT_JSON = """
            {"opportunity":{"id":"006J000000NwTrAIAV","name":"Northwind Traders - pump order","closeDate":"2026-12-12",
             "currencyIsoCode":"INR","amountMinor":13220000},
             "account":{"id":"001J000000NwTrAIAQ","name":"Northwind Traders",
             "shippingAddress":{"street":"14 Harbour Road","city":"Pune","state":"MH","postalCode":"411001","country":"IN"}},
             "lines":[{"lineNo":1,"productCode":"SKU-PUMP-100","erpProductId":"P-000101","quantity":10,"unitPriceMinor":1250000},
                      {"lineNo":2,"productCode":"SKU-VALVE-020","erpProductId":"P-000102","quantity":4,"unitPriceMinor":180000}],
             "submittedBy":"005J0000004AbCdIAK","submittedAt":"2026-12-12T09:41:04.812Z"}""";

    private Northwind() {
    }
}
