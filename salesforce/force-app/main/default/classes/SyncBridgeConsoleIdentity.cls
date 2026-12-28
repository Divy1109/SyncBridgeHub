/** CHG-06. The principal always comes from Salesforce's current access token. */
@RestResource(urlMapping='/syncbridge/console/me')
global with sharing class SyncBridgeConsoleIdentity {
    @HttpGet
    global static Map<String, String> me() {
        String role = resolve(FeatureManagement.checkPermission('SyncBridge_Admin'),
            FeatureManagement.checkPermission('SyncBridge_Operator'),
            FeatureManagement.checkPermission('SyncBridge_Viewer'));
        if (role == null) {
            RestContext.response.statusCode = 403;
            return new Map<String, String>();
        }
        return new Map<String, String>{
            'orgId' => UserInfo.getOrganizationId(), 'userId' => UserInfo.getUserId(),
            'username' => UserInfo.getUserName(), 'role' => role
        };
    }

    @TestVisible
    private static String resolve(Boolean admin, Boolean operator, Boolean viewer) {
        return admin ? 'admin' : operator ? 'operator' : viewer ? 'viewer' : null;
    }
}
