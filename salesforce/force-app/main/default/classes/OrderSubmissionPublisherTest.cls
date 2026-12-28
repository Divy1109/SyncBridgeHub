@IsTest
private class OrderSubmissionPublisherTest {

    private static Long num(Object value) {
        return Decimal.valueOf(String.valueOf(value)).longValue();
    }

    private static String wonStage() {
        return [SELECT ApiName FROM OpportunityStage WHERE IsWon = true AND IsActive = true LIMIT 1].ApiName;
    }

    private static String openStage() {
        return [SELECT ApiName FROM OpportunityStage WHERE IsClosed = false AND IsActive = true LIMIT 1].ApiName;
    }

    private static PricebookEntry priceEntry(String productCode, String erpId, Decimal unitPrice) {
        Product2 product = new Product2(Name = productCode, ProductCode = productCode, IsActive = true,
                SB_ERP_Product_Id__c = erpId);
        insert product;
        PricebookEntry entry = new PricebookEntry(Pricebook2Id = Test.getStandardPricebookId(), Product2Id = product.Id,
                UnitPrice = unitPrice, IsActive = true);
        insert entry;
        return entry;
    }

    private static Account account() {
        Account a = new Account(Name = 'Northwind Traders', ShippingStreet = '14 Harbour Road', ShippingCity = 'Pune',
                ShippingPostalCode = '411001');
        if (OrderSubmissionPublisher.HAS_ADDRESS_CODES) { // state and country picklists on: codes, not text
            a.put('ShippingCountryCode', 'IN');
            a.put('ShippingStateCode', 'MH');
        } else {
            a.ShippingCountry = 'IN';
            a.ShippingState = 'MH';
        }
        insert a;
        return a;
    }

    private static List<Opportunity> openOpportunities(Account a, Integer count, PricebookEntry entry, Decimal quantity) {
        List<Opportunity> opps = new List<Opportunity>();
        String open = openStage();
        for (Integer i = 0; i < count; i++) {
            opps.add(new Opportunity(Name = 'Synthetic order ' + i, AccountId = a.Id, StageName = open,
                    CloseDate = Date.newInstance(2026, 12, 12), Pricebook2Id = Test.getStandardPricebookId()));
        }
        insert opps;
        List<OpportunityLineItem> lines = new List<OpportunityLineItem>();
        for (Opportunity opp : opps) {
            lines.add(new OpportunityLineItem(OpportunityId = opp.Id, PricebookEntryId = entry.Id, Quantity = quantity,
                    UnitPrice = entry.UnitPrice));
        }
        insert lines;
        return opps;
    }

    private static void win(List<Opportunity> opps) {
        String won = wonStage();
        for (Opportunity opp : opps) {
            opp.StageName = won;
        }
        update opps;
    }

    @IsTest // TS-021, FR-40, BR-12: 200 wins in one transaction → 200 events in one publish call, each PENDING
    static void twoHundredWinsInOneTransactionPublishTwoHundredEventsInOneCall() {
        OrderSubmissionPublisher.eventsEnabledOverride = true;
        List<Opportunity> opps = openOpportunities(account(), 200, priceEntry('SKU-PUMP-100', 'P-000101', 12500), 1);

        Test.startTest();
        win(opps);
        Test.stopTest();

        Assert.areEqual(1, OrderSubmissionPublisher.publishCalls, 'one EventBus.publish call for the whole batch');
        Assert.areEqual(200, OrderSubmissionPublisher.lastPublished.size());
        Map<Id, Opportunity> saved = new Map<Id, Opportunity>(
                [SELECT Id, SB_Sync_Status__c, SB_Correlation_Id__c FROM Opportunity WHERE Id IN :opps]);
        Set<String> correlations = new Set<String>();
        for (SB_Order_Submitted__e e : OrderSubmissionPublisher.lastPublished) {
            Opportunity opp = saved.get(e.Opportunity_Id__c);
            Assert.areEqual('PENDING', opp.SB_Sync_Status__c);
            Assert.areEqual(opp.SB_Correlation_Id__c, e.Correlation_Id__c);
            Assert.areEqual(1, e.Schema_Version__c);
            correlations.add(e.Correlation_Id__c);
        }
        Assert.areEqual(200, correlations.size(), 'one new correlation ID per win');
    }

    @IsTest // TS-022, ADR-0008: the event publishes after commit, so a rolled-back win publishes nothing
    static void aRolledBackWinPublishesNothing() {
        OrderSubmissionPublisher.eventsEnabledOverride = true;
        List<Opportunity> opps = openOpportunities(account(), 1, priceEntry('SKU-PUMP-100', 'P-000101', 12500), 1);

        Test.startTest();
        Savepoint sp = Database.setSavepoint();
        win(opps);
        Database.rollback(sp);
        Test.stopTest();

        Assert.areEqual(1, OrderSubmissionPublisher.publishCalls, 'the trigger did publish inside the transaction');
        Assert.areEqual(0, Limits.getPublishImmediateDml(),
                'no publish-immediately event: SB_Order_Submitted__e is Publish After Commit and is dropped on rollback');
        Opportunity opp = [SELECT StageName, SB_Sync_Status__c FROM Opportunity WHERE Id = :opps[0].Id];
        Assert.areEqual(openStage(), opp.StageName);
        Assert.isNull(opp.SB_Sync_Status__c, 'the PENDING mark was rolled back with the win');
    }

    @IsTest // docs/12 §4.4: header, shipping address and lines in minor units; the amount is the sum of the lines
    static void snapshotCarriesTheOrderInMinorUnits() {
        OrderSubmissionPublisher.eventsEnabledOverride = true;
        Account a = account();
        PricebookEntry pump = priceEntry('SKU-PUMP-100', 'P-000101', 12500);
        PricebookEntry valve = priceEntry('SKU-VALVE-020', 'P-000102', 1800);
        List<Opportunity> opps = openOpportunities(a, 1, pump, 10);
        insert new OpportunityLineItem(OpportunityId = opps[0].Id, PricebookEntryId = valve.Id, Quantity = 4,
                UnitPrice = 1800);

        win(opps);

        SB_Order_Submitted__e e = OrderSubmissionPublisher.lastPublished[0];
        Assert.areEqual(a.Id, e.Account_Id__c);
        Map<String, Object> s = (Map<String, Object>) JSON.deserializeUntyped(e.Snapshot_Json__c);
        Map<String, Object> opp = (Map<String, Object>) s.get('opportunity');
        Assert.areEqual(opps[0].Id, (String) opp.get('id'));
        Assert.areEqual('2026-12-12', opp.get('closeDate'));
        Assert.areEqual(UserInfo.getDefaultCurrency(), opp.get('currencyIsoCode'));
        Assert.areEqual(13220000, num(opp.get('amountMinor')));
        Map<String, Object> address = (Map<String, Object>) ((Map<String, Object>) s.get('account')).get('shippingAddress');
        Assert.areEqual('Pune', address.get('city'));
        Assert.areEqual('IN', address.get('country'));
        Assert.areEqual('MH', address.get('state'));
        List<Object> lines = (List<Object>) s.get('lines');
        Assert.areEqual(2, lines.size());
        Map<String, Object> first = (Map<String, Object>) lines[0];
        Assert.areEqual(1, num(first.get('lineNo')));
        Assert.areEqual('P-000101', first.get('erpProductId'));
        Assert.areEqual(10, num(first.get('quantity')));
        Assert.areEqual(1250000, num(first.get('unitPriceMinor')));
        Assert.areEqual(UserInfo.getUserId(), s.get('submittedBy'));
        Assert.isTrue(((String) s.get('submittedAt')).endsWith('Z'));
    }

    @IsTest // BR-02 is the hub's: a fractional quantity is sent as it is, not rounded into a different order
    static void aFractionalQuantityIsSentAsItIs() {
        OrderSubmissionPublisher.eventsEnabledOverride = true;
        List<Opportunity> opps = openOpportunities(account(), 1, priceEntry('SKU-HOSE-001', 'P-000103', 40), 2.5);

        win(opps);

        Map<String, Object> s = (Map<String, Object>) JSON.deserializeUntyped(
                OrderSubmissionPublisher.lastPublished[0].Snapshot_Json__c);
        Object quantity = ((Map<String, Object>) ((List<Object>) s.get('lines'))[0]).get('quantity');
        Assert.areEqual(2.5, Decimal.valueOf(String.valueOf(quantity)));
    }

    @IsTest // ADR-0008 §3: with the kill switch off the win is still PENDING, but nothing is published
    static void killSwitchOffMarksPendingButPublishesNothing() {
        OrderSubmissionPublisher.eventsEnabledOverride = false;
        List<Opportunity> opps = openOpportunities(account(), 3, priceEntry('SKU-PUMP-100', 'P-000101', 12500), 1);

        win(opps);

        Assert.areEqual(0, OrderSubmissionPublisher.publishCalls);
        for (Opportunity opp : [SELECT SB_Sync_Status__c, SB_Correlation_Id__c FROM Opportunity WHERE Id IN :opps]) {
            Assert.areEqual('PENDING', opp.SB_Sync_Status__c);
            Assert.isNotNull(opp.SB_Correlation_Id__c);
        }
    }

    @IsTest // BR-01: editing a won Opportunity (as the hub's write-back does) is not a new win
    static void editingAWonOpportunityPublishesNoSecondEvent() {
        OrderSubmissionPublisher.eventsEnabledOverride = true;
        List<Opportunity> opps = openOpportunities(account(), 1, priceEntry('SKU-PUMP-100', 'P-000101', 12500), 1);
        win(opps);
        String correlation = [SELECT SB_Correlation_Id__c FROM Opportunity WHERE Id = :opps[0].Id].SB_Correlation_Id__c;

        update new Opportunity(Id = opps[0].Id, SB_ERP_Order_Id__c = 'O-000001', SB_Sync_Status__c = 'SYNCED');

        Assert.areEqual(1, OrderSubmissionPublisher.publishCalls);
        Opportunity saved = [SELECT SB_Sync_Status__c, SB_Correlation_Id__c FROM Opportunity WHERE Id = :opps[0].Id];
        Assert.areEqual('SYNCED', saved.SB_Sync_Status__c);
        Assert.areEqual(correlation, saved.SB_Correlation_Id__c);
    }

    @IsTest // ADR-0008 §3: the deployed Default record leaves order events on
    static void theDefaultSettingLeavesOrderEventsOn() {
        Assert.isTrue(OrderSubmissionPublisher.eventsEnabled());
    }

    @IsTest
    static void minorUnitsRoundHalfUp() {
        Assert.areEqual(125000, OrderSubmissionPublisher.toMinor(1250));
        Assert.areEqual(1, OrderSubmissionPublisher.toMinor(0.005));
        Assert.isNull(OrderSubmissionPublisher.toMinor(null));
    }
}
