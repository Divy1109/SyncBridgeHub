@IsTest
private class SyncBridgeConsoleIdentityTest {
    // CTS-003. A lower permission cannot override an admin and no role means no access.
    @IsTest static void precedenceAndDenial() {
        Assert.areEqual('admin', SyncBridgeConsoleIdentity.resolve(true, true, true));
        Assert.areEqual('operator', SyncBridgeConsoleIdentity.resolve(false, true, true));
        Assert.areEqual('viewer', SyncBridgeConsoleIdentity.resolve(false, false, true));
        Assert.isNull(SyncBridgeConsoleIdentity.resolve(false, false, false));
    }

    // CTS-050. An authorised response must be bound to the current user and org.
    @IsTest static void currentIdentityOnly() {
        RestContext.response = new RestResponse();
        Map<String, String> result = SyncBridgeConsoleIdentity.me();
        if (result.isEmpty()) {
            Assert.areEqual(403, RestContext.response.statusCode);
        } else {
            Assert.areEqual(UserInfo.getUserId(), result.get('userId'));
            Assert.areEqual(UserInfo.getOrganizationId(), result.get('orgId'));
            Assert.areEqual(UserInfo.getUserName(), result.get('username'));
        }
    }
}
