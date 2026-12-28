# SyncBridge · Salesforce project (CMP-13, CMP-14)

Two parts: the order publisher and the integration user's metadata (CMP-13, T-2.1/T-2.2), and the Sync Monitor console (CMP-14).

## Order publisher and integration metadata (CMP-13)

| Path | What it is |
|---|---|
| `objects/Account`, `Opportunity`, `Product2`, `PricebookEntry` | The `SB_*` fields of [docs/12 §2.1](../docs/12-INTEGRATION-DESIGN.md#21-org-configuration-salesforce-package-cmp-13-and-manual-setup-steps) |
| `objects/SB_Order_Submitted__e` | The order event, Publish After Commit ([docs/12 §4.4](../docs/12-INTEGRATION-DESIGN.md)) |
| `objects/SB_Integration_Setting__mdt`, `customMetadata/` | Kill switch `Order_Events_Enabled__c`, record `Default` = on |
| `triggers/OpportunityTrigger`, `classes/OpportunityTriggerHandler`, `classes/OrderSubmissionPublisher` | A win (`IsWon` false → true) gets `PENDING` and a correlation ID before update, and one event per Opportunity in one publish after update ([ADR-0008](../docs/adr/0008-order-intake-platform-event.md)) |
| `permissionsets/SyncBridge_Integration` | The integration user's permissions ([docs/14 §2](../docs/14-SECURITY-ARCHITECTURE.md)) |
| `layouts/Account-Account Layout`, `layouts/Opportunity-Opportunity Layout` | The org's default layouts (retrieved 17 Dec 2026) with a read-only "SyncBridge" section of the `SB_*` fields, which holders of a Monitor permission set can read |

Deploy (Apex tests TS-021, TS-022 and six more run in the org; [evidence](../docs/evidence/S2-apex-tests-20261217.md)), then assign the permission set:

```bash
D=force-app/main/default
sf project deploy start --target-org syncbridge --test-level RunSpecifiedTests --tests OrderSubmissionPublisherTest --source-dir $D/objects --source-dir $D/customMetadata --source-dir $D/permissionsets/SyncBridge_Integration.permissionset-meta.xml --source-dir $D/classes/OpportunityTriggerHandler.cls --source-dir $D/classes/OrderSubmissionPublisher.cls --source-dir $D/classes/OrderSubmissionPublisherTest.cls --source-dir $D/triggers
sf org assign permset --name SyncBridge_Integration --on-behalf-of <integration username> --target-org syncbridge
```

Restart the hub afterwards: Salesforce fixes a session's permissions when it starts, and the hub keeps its token for up to 60 minutes.

## Sync Monitor console (CMP-14)

The Sync Monitor console and its Apex controller ([docs/07 CMP-14](../docs/07-SYSTEM-ARCHITECTURE.md#cmp-14--sync-monitor-lwc), [ADR-0010](../docs/adr/0010-ops-api-jwt-named-credential.md)). All data shown comes from the ops-api; nothing here stores integration state.

| Path | What it is |
|---|---|
| `lwc/syncMonitor` | Console tabs: Overview, Records, Sagas, DLQ, Conflicts, Reconciliation (docs/06 §8); `tabs.js` maps each action to its route and least role (docs/11 §3) |
| `lwc/syncPanel` | One list with the row actions the user's role allows; dry run → reason → mutation with one `Idempotency-Key` per click |
| `lwc/syncActionDialog` | Reason (10–500 characters) and the dry-run preview (effects, risk, or why it is blocked) |
| `lwc/syncRecordStatus` | Account and Opportunity record page: sync status, ERP ID, warnings, timeline (API-05, API-36) |
| `classes/SyncMonitorController` | `with sharing`; checks route and custom permission before each callout to `callout:SyncBridge_OpsApi`; adds actor and correlation headers |
| `customPermissions`, `permissionsets` | `SyncBridge_Viewer/Operator/Admin` and the `SyncBridge_Monitor_*` sets that grant them with the matching External Credential principal |
| `namedCredentials/SyncBridge_OpsApi` | Points to the ops-api; the URL is a placeholder until the AWS domain exists |

### Tests

```bash
npm ci
npm test
```

Jest covers the four components (TS-020). The Apex tests (`SyncMonitorControllerTest`) run in an org only.

### Deploying to the org (Phase F, needs B-3 and B-4)

The certificate is made in the org and never leaves it; the repository holds everything else, with two placeholders that are org-specific: the org ID (`00D_ORG_ID_PLACEHOLDER` in the External Credential) and the ops-api host (`ops.syncbridge.example` in the Named Credential). Fill them in a scratch copy, never in a commit.

1. **Certificate.** Setup → Certificate and Key Management → Create Self-Signed Certificate `SyncBridge_OpsApi_Signing` (2048-bit, **Exportable Private Key off**).
2. **Hub settings.** Retrieve the public certificate (`sf project retrieve start --metadata Certificate:SyncBridge_OpsApi_Signing`) and put it, and the 18-character org ID, into SSM `opsapi/sf-signing-cert-pem` and `opsapi/expected-issuer`; then restart the hub (it reads them at start).
3. **Deploy** from a scratch copy with the placeholders replaced (the External Credential, its three principals and the `sub` formula come with it):

   ```bash
   sf project deploy start --source-dir force-app --test-level RunSpecifiedTests --tests SyncMonitorControllerTest --target-org syncbridge
   ```

   The JWT protocol cannot give principals their own claims, so `sub` is one formula over the custom permissions, highest role first ([ADR-0010 amendment](../docs/adr/0010-ops-api-jwt-named-credential.md#amendment--17-dec-2026--sub-from-the-custom-permissions-t-61)).
4. **Check the JWT (T-6.1)** with a real call from Anonymous Apex as a user holding a Monitor permission set: `callout:SyncBridge_OpsApi/status` must answer 200. A 401 names the failing claim in its `WWW-Authenticate` header. Never send the token to a third-party request bin.
5. **Rotation:** a new certificate goes into `opsapi/sf-signing-cert-pem-next` first (RB-10).
6. **Assign** `SyncBridge_Monitor_Operator` (or `_Viewer`, `_Admin`) to users. The deploy brings the tab `Sync_Monitor` (App Launcher → "Sync Monitor", visible through the three Monitor permission sets) and the record pages `SyncBridge_Account_Record_Page` and `SyncBridge_Opportunity_Record_Page` (standard highlights, details and related lists, with `syncRecordStatus` in the sidebar), and the default Account and Opportunity layouts with their "SyncBridge" section. Activate each page once: Setup → Lightning App Builder → the page → Activation → Assign as Org Default → Desktop. Lightning caches components, so a changed component can take a few minutes to appear after a deploy.
7. **Acceptance (FR-37 AC):** run the demo steps 4–5 (pause and resume `sf-write`, replay a DLQ message) from the console.
