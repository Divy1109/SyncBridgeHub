/**
 * ADR-0008 §1–§3, docs/12 §4.4: turns won Opportunities into SB_Order_Submitted__e v1 events with the order snapshot,
 * one query for all of them and one EventBus.publish call. The event publishes after commit, so a rolled-back win
 * publishes nothing (TS-022). Money is in minor units (integers), as the hub expects.
 *
 * Runs without sharing: the snapshot must be complete whatever the winning user can see, and it reads only the
 * Opportunities that user has just updated, with their Account and line items.
 */
public without sharing class OrderSubmissionPublisher {

    public static final Integer SCHEMA_VERSION = 1;
    private static final String SETTING = 'Default';

    @TestVisible
    static Integer publishCalls = 0;
    @TestVisible
    static List<SB_Order_Submitted__e> lastPublished = new List<SB_Order_Submitted__e>();
    @TestVisible
    static Boolean eventsEnabledOverride;

    public static void publish(List<Opportunity> won) {
        if (won.isEmpty() || !eventsEnabled()) {
            return; // kill switch: PENDING is set, reconciliation finds the win later (FR-34)
        }
        Map<Id, String> correlation = new Map<Id, String>();
        for (Opportunity opp : won) {
            correlation.put(opp.Id, opp.SB_Correlation_Id__c);
        }
        List<SB_Order_Submitted__e> events = new List<SB_Order_Submitted__e>();
        for (Opportunity opp : load(correlation.keySet())) {
            events.add(new SB_Order_Submitted__e(
                    Opportunity_Id__c = opp.Id,
                    Account_Id__c = opp.AccountId,
                    Correlation_Id__c = correlation.get(opp.Id),
                    Schema_Version__c = SCHEMA_VERSION,
                    Snapshot_Json__c = snapshot(opp)));
        }
        publishCalls++;
        lastPublished = events;
        List<Database.SaveResult> results = EventBus.publish(events);
        for (Database.SaveResult r : results) {
            if (!r.isSuccess()) {
                // The win itself must not fail; reconciliation finds a Closed Won Opportunity without a saga (FR-34).
                System.debug(LoggingLevel.ERROR, 'SB_Order_Submitted__e not published: ' + r.getErrors());
            }
        }
    }

    @TestVisible
    static Boolean eventsEnabled() {
        if (eventsEnabledOverride != null) {
            return eventsEnabledOverride;
        }
        SB_Integration_Setting__mdt setting = SB_Integration_Setting__mdt.getInstance(SETTING);
        return setting == null || setting.Order_Events_Enabled__c;
    }

    private static List<Opportunity> load(Set<Id> ids) {
        String currencyField = UserInfo.isMultiCurrencyOrganization() ? ', CurrencyIsoCode' : '';
        return Database.query('SELECT Id, Name, CloseDate, Amount, AccountId' + currencyField
                + ', Account.Name, Account.ShippingStreet, Account.ShippingCity, Account.ShippingState'
                + ', Account.ShippingPostalCode, Account.ShippingCountry'
                + (HAS_ADDRESS_CODES ? ', Account.ShippingStateCode, Account.ShippingCountryCode' : '')
                + ', (SELECT Quantity, UnitPrice, Product2.ProductCode, Product2.SB_ERP_Product_Id__c'
                + ' FROM OpportunityLineItems ORDER BY SortOrder, CreatedDate)'
                + ' FROM Opportunity WHERE Id IN :ids');
    }

    @TestVisible
    static String snapshot(Opportunity opp) {
        JSONGenerator g = JSON.createGenerator(false);
        g.writeStartObject();
        g.writeFieldName('opportunity');
        g.writeStartObject();
        g.writeStringField('id', opp.Id);
        writeString(g, 'name', opp.Name);
        writeString(g, 'closeDate', opp.CloseDate == null ? null : String.valueOf(opp.CloseDate));
        writeString(g, 'currencyIsoCode', currencyOf(opp));
        writeMinor(g, 'amountMinor', opp.Amount);
        g.writeEndObject();

        g.writeFieldName('account');
        g.writeStartObject();
        writeString(g, 'id', opp.AccountId);
        writeString(g, 'name', opp.Account?.Name);
        g.writeFieldName('shippingAddress');
        g.writeStartObject();
        writeString(g, 'street', opp.Account?.ShippingStreet);
        writeString(g, 'city', opp.Account?.ShippingCity);
        writeString(g, 'state', addressPart(opp.Account, 'ShippingStateCode', 'ShippingState'));
        writeString(g, 'postalCode', opp.Account?.ShippingPostalCode);
        writeString(g, 'country', addressPart(opp.Account, 'ShippingCountryCode', 'ShippingCountry'));
        g.writeEndObject();
        g.writeEndObject();

        g.writeFieldName('lines');
        g.writeStartArray();
        Integer lineNo = 0;
        for (OpportunityLineItem line : opp.OpportunityLineItems) {
            g.writeStartObject();
            g.writeNumberField('lineNo', ++lineNo);
            writeString(g, 'productCode', line.Product2?.ProductCode);
            writeString(g, 'erpProductId', line.Product2?.SB_ERP_Product_Id__c);
            if (line.Quantity == null) {
                g.writeNullField('quantity');
            } else if (line.Quantity == line.Quantity.round(System.RoundingMode.DOWN)) {
                g.writeNumberField('quantity', line.Quantity.longValue());
            } else {
                g.writeNumberField('quantity', line.Quantity); // the hub rejects a fractional quantity (BR-02)
            }
            writeMinor(g, 'unitPriceMinor', line.UnitPrice);
            g.writeEndObject();
        }
        g.writeEndArray();

        g.writeStringField('submittedBy', UserInfo.getUserId());
        g.writeStringField('submittedAt', Datetime.now().formatGmt('yyyy-MM-dd\'T\'HH:mm:ss.SSS\'Z\''));
        g.writeEndObject();
        return g.getAsString();
    }

    /** With state and country picklists on, the ISO codes (IN, MH) the hub expects; otherwise the typed text. */
    @TestVisible
    static final Boolean HAS_ADDRESS_CODES = Schema.SObjectType.Account.fields.getMap().containsKey('shippingcountrycode');

    private static String addressPart(Account a, String codeField, String textField) {
        if (a == null) {
            return null;
        }
        String code = HAS_ADDRESS_CODES ? (String) a.get(codeField) : null;
        return code != null ? code : (String) a.get(textField);
    }

    private static String currencyOf(Opportunity opp) {
        return UserInfo.isMultiCurrencyOrganization() ? (String) opp.get('CurrencyIsoCode') : UserInfo.getDefaultCurrency();
    }

    /** Two-decimal currencies: 1250.00 → 125000. */
    @TestVisible
    static Long toMinor(Decimal amount) {
        return amount == null ? null : (amount * 100).setScale(0, System.RoundingMode.HALF_UP).longValue();
    }

    private static void writeMinor(JSONGenerator g, String name, Decimal amount) {
        if (amount == null) {
            g.writeNullField(name);
        } else {
            g.writeNumberField(name, toMinor(amount));
        }
    }

    private static void writeString(JSONGenerator g, String name, String value) {
        if (value == null) {
            g.writeNullField(name);
        } else {
            g.writeStringField(name, value);
        }
    }
}
