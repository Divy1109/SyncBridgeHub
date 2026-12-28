/** CMP-14 controller: route and role checks before the callout, headers, reason rule, problem details (TS-020). */
@IsTest
private class SyncMonitorControllerTest {

    private static final String KEY = '0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80';

    /** Records the request and answers with a fixed status and body. */
    private class OpsApiMock implements HttpCalloutMock {
        final Integer status;
        final String body;
        HttpRequest last;
        Integer calls = 0;

        OpsApiMock(Integer status, String body) {
            this.status = status;
            this.body = body;
        }

        public HttpResponse respond(HttpRequest req) {
            last = req;
            calls++;
            HttpResponse res = new HttpResponse();
            res.setStatusCode(status);
            res.setHeader('Content-Type', 'application/json');
            res.setBody(body);
            return res;
        }
    }

    private static User userWith(String permissionSet) {
        Profile p = [SELECT Id FROM Profile WHERE Name = 'Standard User' LIMIT 1];
        String unique = String.valueOf(Math.abs(Crypto.getRandomLong()));
        User u = new User(Alias = 'sbmon', Email = 'monitor' + unique + '@syncbridge.example',
                Username = 'monitor' + unique + '@syncbridge.example', LastName = 'Monitor', ProfileId = p.Id,
                EmailEncodingKey = 'UTF-8', LanguageLocaleKey = 'en_US', LocaleSidKey = 'en_IN',
                TimeZoneSidKey = 'Asia/Kolkata');
        insert u;
        if (permissionSet != null) {
            Id ps = [SELECT Id FROM PermissionSet WHERE Name = :permissionSet].Id;
            insert new PermissionSetAssignment(AssigneeId = u.Id, PermissionSetId = ps);
        }
        return u;
    }

    @IsTest
    static void viewerReadsWithActorAndCorrelationHeaders() {
        OpsApiMock mock = new OpsApiMock(200, '{"items":[]}');
        Test.setMock(HttpCalloutMock.class, mock);
        User viewer = userWith('SyncBridge_Monitor_Viewer');
        System.runAs(viewer) {
            Test.startTest();
            SyncMonitorController.Result r = SyncMonitorController.read('/dlq-messages?status=NEW');
            Test.stopTest();
            Assert.areEqual(200, r.status);
            Assert.areEqual('callout:SyncBridge_OpsApi/dlq-messages?status=NEW', mock.last.getEndpoint());
            Assert.areEqual('GET', mock.last.getMethod());
            Assert.areEqual(String.valueOf(viewer.Id), mock.last.getHeader('X-SB-Actor-Id'));
            Assert.areEqual(viewer.Username, mock.last.getHeader('X-SB-Actor-Name'));
            Assert.areEqual(r.correlationId, mock.last.getHeader('X-Correlation-Id'));
            Assert.isNull(mock.last.getHeader('Idempotency-Key'));
            Assert.areEqual('VIEWER', SyncMonitorController.access().role);
            Assert.isFalse(SyncMonitorController.access().canOperate);
        }
    }

    @IsTest
    static void viewerCannotReplayAndNoCalloutIsMade() { // TS-020: the role is checked before the callout
        OpsApiMock mock = new OpsApiMock(202, '{}');
        Test.setMock(HttpCalloutMock.class, mock);
        System.runAs(userWith('SyncBridge_Monitor_Viewer')) {
            try {
                SyncMonitorController.mutate('POST', '/dlq-messages/' + KEY + '/replay', '{}',
                        'ERP fixed the customer record', KEY);
                Assert.fail('a viewer may not replay');
            } catch (AuraHandledException e) {
                Assert.areEqual('Your Sync Monitor role does not allow this action.', e.getMessage());
            }
        }
        Assert.areEqual(0, mock.calls);
    }

    @IsTest
    static void operatorReplaysWithReasonAndKey() {
        OpsApiMock mock = new OpsApiMock(202, '{"id":"x","status":"REPLAY_REQUESTED"}');
        Test.setMock(HttpCalloutMock.class, mock);
        System.runAs(userWith('SyncBridge_Monitor_Operator')) {
            Test.startTest();
            SyncMonitorController.Result r = SyncMonitorController.mutate('POST', '/dlq-messages/' + KEY + '/replay',
                    null, '  ERP fixed the customer record  ', KEY);
            Test.stopTest();
            Assert.areEqual(202, r.status);
            Assert.areEqual(KEY, mock.last.getHeader('Idempotency-Key'));
            Map<String, Object> sent = (Map<String, Object>) JSON.deserializeUntyped(mock.last.getBody());
            Assert.areEqual('ERP fixed the customer record', sent.get('reason'), 'trimmed');
        }
    }

    @IsTest
    static void reasonIsRequired() { // TS-020: 10 to 500 characters
        OpsApiMock mock = new OpsApiMock(202, '{}');
        Test.setMock(HttpCalloutMock.class, mock);
        System.runAs(userWith('SyncBridge_Monitor_Operator')) {
            for (String reason : new List<String>{ null, '', 'too short', 'x'.repeat(501) }) {
                try {
                    SyncMonitorController.mutate('POST', '/dlq-messages/' + KEY + '/replay', '{}', reason, KEY);
                    Assert.fail('reason ' + reason + ' must be refused');
                } catch (AuraHandledException e) {
                    Assert.areEqual('A reason of 10 to 500 characters is required.', e.getMessage());
                }
            }
        }
        Assert.areEqual(0, mock.calls);
    }

    @IsTest
    static void discardNeedsAnAdmin() {
        Test.setMock(HttpCalloutMock.class, new OpsApiMock(200, '{}'));
        User operator = userWith('SyncBridge_Monitor_Operator');
        User admin = userWith('SyncBridge_Monitor_Admin');
        Test.startTest(); // the users' DML is committed before the callout
        System.runAs(operator) {
            try {
                SyncMonitorController.mutate('POST', '/dlq-messages/' + KEY + '/discard', '{}',
                        'Duplicate of an order already in the ERP', KEY);
                Assert.fail('discard is SB_ADMIN only');
            } catch (AuraHandledException e) {
                Assert.areEqual('Your Sync Monitor role does not allow this action.', e.getMessage());
            }
        }
        System.runAs(admin) {
            Assert.areEqual(200, SyncMonitorController.mutate('POST', '/dlq-messages/' + KEY + '/discard', '{}',
                    'Duplicate of an order already in the ERP', KEY).status);
            Assert.isTrue(SyncMonitorController.access().canAdmin);
        }
        Test.stopTest();
    }

    @IsTest
    static void dryRunSendsNoKeyAndOnlyRecoveryRoutesOfferIt() {
        OpsApiMock mock = new OpsApiMock(200, '{"dryRun":true,"allowed":true}');
        Test.setMock(HttpCalloutMock.class, mock);
        User operator = userWith('SyncBridge_Monitor_Operator');
        Test.startTest(); // the user's DML is committed before the callout
        System.runAs(operator) {
            SyncMonitorController.preview('POST', '/sagas/' + KEY + '/retry', '{"expectedVersion":3}');
            Assert.areEqual('callout:SyncBridge_OpsApi/sagas/' + KEY + '/retry?dryRun=true', mock.last.getEndpoint());
            Assert.isNull(mock.last.getHeader('Idempotency-Key'));
            try {
                SyncMonitorController.preview('POST', '/reconciliation-runs', '{}');
                Assert.fail('API-26 has no dry run');
            } catch (AuraHandledException e) {
                Assert.areEqual('Unknown Sync Monitor request.', e.getMessage());
            }
        }
        Test.stopTest();
    }

    @IsTest
    static void unknownOrUnsafePathsAreRefused() {
        OpsApiMock mock = new OpsApiMock(200, '{}');
        Test.setMock(HttpCalloutMock.class, mock);
        System.runAs(userWith('SyncBridge_Monitor_Admin')) {
            for (String path : new List<String>{ '/actuator/env', '/sagas/../status', 'https://elsewhere.example/x',
                    '/status\nX-Evil: 1' }) {
                try {
                    SyncMonitorController.read(path);
                    Assert.fail(path + ' must be refused');
                } catch (AuraHandledException e) {
                    Assert.areEqual('Unknown Sync Monitor request.', e.getMessage());
                }
            }
        }
        Assert.areEqual(0, mock.calls);
    }

    @IsTest
    static void problemDetailsReachTheComponent() {
        Test.setMock(HttpCalloutMock.class, new OpsApiMock(409,
                '{"type":"urn:syncbridge:problem:invalid-state","code":"invalid-state",'
                + '"detail":"The saga has passed its pivot; the ERP order is confirmed"}'));
        User operator = userWith('SyncBridge_Monitor_Operator');
        Test.startTest(); // the user's DML is committed before the callout
        System.runAs(operator) {
            try {
                SyncMonitorController.mutate('POST', '/sagas/' + KEY + '/compensation', '{"expectedVersion":4}',
                        'Customer cancelled the order by phone', KEY);
                Assert.fail('409 must be thrown');
            } catch (AuraHandledException e) {
                Assert.areEqual('The saga has passed its pivot; the ERP order is confirmed (invalid-state)',
                        e.getMessage());
            }
        }
        Test.stopTest();
    }

    @IsTest
    static void userWithoutAPermissionSetHasNoAccess() {
        System.runAs(userWith(null)) {
            try {
                SyncMonitorController.access();
                Assert.fail('no SyncBridge permission set');
            } catch (AuraHandledException e) {
                Assert.isTrue(e.getMessage().startsWith('You do not have access'));
            }
        }
    }
}
