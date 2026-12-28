# Evidence · T-6.1 and the Sync Monitor console in the DE org · 17 Dec 2026

Org: the Developer Edition org of docs/19 §5 (address and org ID not recorded). Hub: the AWS demo stack, image `ce98068`. Data: synthetic.

## 1. What the JWT protocol accepts (check-only deploys)

| Attempt | Result |
|---|---|
| `JwtBodyClaim` `sub` in each principal's `parameterGroup` (`sb_admin`, `sb_operator`, `sb_viewer`) | Refused: "The ParameterName field must be unique for the following external credential parameter types: JwtBodyClaim." |
| Per-principal `AuthParameter` `role`, read by a common `sub` = `{!$Credential.SyncBridge_OpsApi_Cred.role}` | Refused: "The authentication protocol \"Jwt\" doesn't support the following external credential parameter type(s): AuthParameter." |
| Common `sub` = `{!IF($Permission.SyncBridge_Admin, "sb-admin", IF($Permission.SyncBridge_Operator, "sb-operator", IF($Permission.SyncBridge_Viewer, "sb-viewer", "none")))}` | Accepted (ADR-0010 amendment) |

Claims created by Setup for protocol JWT: `iss`, `aud`, `exp` (+120 s), `iat`, `nbf` (body); `alg` RS256, `typ` JWT, `kid` = certificate name (header). Signing certificate `SyncBridge_OpsApi_Signing`, self-signed, 2048-bit, private key not exportable, valid to 16 Dec 2027; SHA-256 fingerprint of the public certificate in the org and in SSM `opsapi/sf-signing-cert-pem` (version 2) is the same: `68:8A:44:DC:…:91:81:54`.

## 2. Console deploy

**Command** (from a scratch copy with the two placeholders filled): `sf project deploy start --source-dir force-app --test-level RunSpecifiedTests --tests SyncMonitorControllerTest --target-org syncbridge`
**Result:** Succeeded, 9 tests, 0 failures, 11170 ms; `SyncMonitorController` 129/134 lines (96%).

| Test | Result | Time |
|---|---|---|
| `discardNeedsAnAdmin` | pass | 2481 ms |
| `dryRunSendsNoKeyAndOnlyRecoveryRoutesOfferIt` | pass | 1306 ms |
| `operatorReplaysWithReasonAndKey` | pass | 1143 ms |
| `problemDetailsReachTheComponent` | pass | 1113 ms |
| `reasonIsRequired` | pass | 969 ms |
| `unknownOrUnsafePathsAreRefused` | pass | 957 ms |
| `userWithoutAPermissionSetHasNoAccess` | pass | 679 ms |
| `viewerCannotReplayAndNoCalloutIsMade` | pass | 1106 ms |
| `viewerReadsWithActorAndCorrelationHeaders` | pass | 1266 ms |

The first check-only run failed 3 of these tests with "You have uncommitted work pending. Please commit or rollback before calling out": they created their test users and called out in the same test context. They now call `Test.startTest()` after creating the users; no assertion changed. These were the first runs of this class in an org (S6 ran only the LWC Jest half of TS-020 locally).

## 3. Real calls from the org to the hub (Anonymous Apex, `callout:SyncBridge_OpsApi`)

Hub restarted after the two SSM values were put; its start-up log no longer warns that the ops-api has no verification key or issuer.

| Caller's Monitor permission sets | Request | Response | Shows |
|---|---|---|---|
| `SyncBridge_Monitor_Admin` | `GET /status` | 200, status body with the three Salesforce channels `ACTIVE` | Signature, `iss`, `aud`, `exp`/`nbf`/`iat` and `sub` accepted |
| `SyncBridge_Monitor_Admin` | `POST /dlq-messages/<unused UUID>/discard?dryRun=true` (admin-only route, API-18) | 404 `not-found` | `sub` = `sb-admin`: the route table let the call through |
| `SyncBridge_Monitor_Viewer` only | same | 403 `forbidden`, "Role not allowed" | `sub` = `sb-viewer`: the formula follows the permission set |
| `SyncBridge_Monitor_Admin` again | same | 404 | Assignment restored |

The token itself was never printed or sent anywhere but the hub (OQ-07). Not tested here: the operator role end to end and a user with a principal but no custom permission (`sub` = `none`); the hub's refusal of an unknown `sub` is covered by its own JWT tests.
