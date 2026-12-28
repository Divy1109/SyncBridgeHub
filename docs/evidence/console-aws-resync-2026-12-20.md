# Opportunity resync on AWS: cause and fix · 20 Dec 2026

Follows [live writes](console-aws-live-writes-2026-12-20.md) §2, where the resync of `006…iZVRQA3` (inbox event 2488) kept failing its gap fetch with `SF_VALIDATION`. Times are UTC.

| Time | Step | Result |
|---|---|---|
| 06:33:25 | Resync requested from the console (audit `RECORD_RESYNC_REQUESTED`, event 2488 `NEEDS_FETCH`) | ✓ |
| 06:33:26 → 06:51:29 | Six gap-fetch attempts, each `SF_VALIDATION`; the warning gave no detail | ✗ |
| 06:44 | ALR-06 (inbox oldest age > 300 s) went to ALARM | as designed |
| 06:52 | Deploy run 4 (50593030878, `9689ade`) rolled out the warning with the error message. Its smoke check then failed on ALR-06 | expected |
| 06:56:02 | Next attempt: `failed (SF_VALIDATION: HTTP 400 INVALID_FIELD); retry in PT5M` | cause visible |

**Cause.** The hub's snapshot query reads `Id, StageName, Amount, AccountId, SystemModstamp, LastModifiedById` from Opportunity.
- In the org, `Opportunity.AccountId` is permissionable (`EntityParticle.IsPermissionable = true`).
- `SyncBridge_Integration` granted no read on it. The integration user has the `Salesforce Integration` licence and profile "Minimum Access - API Only Integrations".
- So the user could not see the field, and Salesforce refused the whole query.

The missed-order query (`MissedOrders`) also reads `AccountId`, so it would have failed the same way. A script checked every permissionable field the hub's queries read against the grants in the org; `Opportunity.AccountId` was the only one missing.

**Fix (20 Dec)**

| Time | Step | Result |
|---|---|---|
| | `IntegrationFieldAccessTest` (FC-54) first failed, naming exactly `Opportunity.AccountId` | red |
| | Added read only, no edit, on `Opportunity.AccountId` to `SyncBridge_Integration` | green |
| | The org's copy of the set, compared field by field, matched the repository except for the new grant. Dry run validated | ✓ |
| ≈07:04 | The deploy succeeded | ✓ |
| 07:01:03 | Last failed attempt (before the deploy took effect), `retry in PT5M30S` | |
| ≈07:06:33 | Next attempt: no further warning | ✓ |
| 07:12 | ALR-06 back to OK, inbox oldest age 0 | ✓ |

**Not yet seen.** The record history entry for the processed resync. The console session ended when deploy run 4 restarted the console, so it is not yet checked in the console.
