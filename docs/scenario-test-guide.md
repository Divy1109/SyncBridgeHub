# Backend scenario test guide

**Status:** v0.1.1 · 21 Dec 2026
**Owner role:** Staff engineer, or anyone checking the hub without the console · **Source of truth for:** how to test the twelve scenarios against the backend alone: the commands, what each one does and the outcome to expect
**Related:** [demo script](demo-script.md) (the recorded eight-scenario demo) · [demo evidence](evidence/demo-2026-12-17.md) · [17 §4 failure catalogue](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests) · [11 ops-api](11-API-SPECIFICATION.md) · [12 §3 mock ERP](12-INTEGRATION-DESIGN.md#3-erp-integration-mock-erp-contract) · console scenario list (`console/shared/scenarios.ts`)

This guide tests the hub, the mock ERP and the Salesforce org **without the console**. It covers the twelve scenarios the console lists as SCN-01 to SCN-12 and keeps the same numbers. Each scenario can be tested in two ways:

- **A · Automated.** Integration tests run the real hub against PostgreSQL, ElasticMQ (SQS), a fake Salesforce and a fake ERP, all in Docker. No org and no AWS are needed, and nothing outside your machine changes. This is how every scenario was proven before the console existed.
- **B · By hand on AWS.** Use the deployed stack and the Developer Edition org, as in the v1.0.0 demo of 16–17 Dec 2026. You make the change in Salesforce or in the ERP and read the result from the hub.

Labels used below:

- **Recorded** means it was done and written down in `docs/evidence/`, with a link.
- **Not run by hand yet** means the steps follow the documented contracts, and the expected outcome comes from the automated test and the design documents, not from a run on AWS.

All data is synthetic (the "Northwind" demo set). Never put an org URL, an org ID, a username, an API key or a token in a command line, a screenshot or a file.

## 1. The scenarios at a glance

| Scenario | What it shows | A · Automated | B · By hand on AWS |
|---|---|---|---|
| SCN-01 A won deal becomes an ERP order | Closed Won starts the order saga; five steps, one ERP order | `OrderSagaIT`, `OrderStateRulesIT` | Recorded ([first order](evidence/S7-first-order-aws-20261217.md)) |
| SCN-02 Ship an order | ERP fulfilment reaches Salesforce; the hub's own write is not sent back | `ErpEventsIT`, `EchoSuppressionIT`, mock ERP `OrderContractIT` | Recorded ([shipping](evidence/S7-shipping-status-aws-20261217.md)) |
| SCN-03 Out of stock | The saga compensates before its pivot and reports the reason | `OrderCompensationIT` | Recorded ([out of stock](evidence/S7-out-of-stock-aws-20261217.md)) |
| SCN-04 Address in both directions | An address edit on either side reaches the other; echoes are suppressed | `AddressSyncIT` | Recorded ([address](evidence/S7-address-sync-aws-20261217.md)) |
| SCN-05 Pause and resume | A paused flow holds ERP commands; resuming delivers each once | `ErpCommandConsumerIT`, `OpsFlowPauseIT` | Recorded ([pause and resume](evidence/S7-pause-resume-aws-20261217.md)) |
| SCN-06 Retry exhaustion and replay | A failing command reaches the DLQ; replay keeps its command ID | `DlqReplayIT`, `PoisonMessageIT`, `PermanentErpErrorIT` | Recorded ([DLQ replay](evidence/S7-dlq-replay-aws-20261217.md)); needs an ERP fault rule |
| SCN-07 Concurrent address edits | Edits on both sides within 2 s open a conflict case; an operator decides | `AddressConflictIT`, `ConflictResolverTest` | Recorded ([conflict](evidence/S7-conflict-aws-20261217.md)) |
| SCN-08 Silent price drift | Reconciliation finds changes made with no event and repairs them | `ReconciliationIT`, `ReconciliationDriftIT` | Recorded ([drift](evidence/S7-drift-repair-aws-20261217.md)) |
| SCN-09 ERP outage | The circuit opens, polling stops, nothing is dead-lettered, work resumes | `ErpOutageIT`, `ErpFlakinessIT`, `ErpTimeoutIT` | Not run by hand yet; needs an ERP fault rule |
| SCN-10 Lost response after commit | The ERP did the work but its reply was lost; the retry gets the stored result | `ErpLostReplyIT`, `OrderSagaCrashIT` | Not run by hand yet; needs an ERP fault rule |
| SCN-11 Duplicate and late events | The same event twice is stored once; an older version is ignored | `InboxDedupIT`, `OrderIntakeIT`, `ListenerCrashIT`, `ErpEventOrderingIT` | Not run by hand yet (duplicates only; a late event is automated only) |
| SCN-12 Quota pressure | A smaller API share stops background writes first | `GovernorLimitIT`, `OpsRecoveryIT` | Not run by hand yet |

**Rule for ERP fault rules on AWS.** The owner decided on 18 Dec 2026 that failure controls run only against an isolated ERP, never on AWS. The 17 Dec demo used a fault rule on AWS once, for SCN-06. Before you arm any fault rule on the AWS ERP (SCN-06, SCN-09, SCN-10), get the owner's approval for that run. Until then, the automated tests are the proof for those scenarios.

## 2. Set-up

### 2.1 For the automated tests

You need:

- JDK 21.
- Docker running. Testcontainers starts PostgreSQL 17, ElasticMQ, WireMock and Toxiproxy.
- This repository. `./mvnw` downloads Maven the first time.

To run everything once (about 7 minutes):

```bash
./mvnw -B -ntp verify
```

Expected: `BUILD SUCCESS`. The hub, the mock ERP and the architecture tests all pass.

To run one scenario's tests, use this form. `-pl` picks the module. `-Dit.test` names the integration tests (classes ending in `IT`; `Class#method` picks one test). `-Dtest` names unit tests (`none` skips them).

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ErpOutageIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

A pass prints `Tests run: N, Failures: 0, Errors: 0, Skipped: 0` and `BUILD SUCCESS`. A failure prints the test's name and assertion. Each test is named for the failure it proves, and docs/17 links it to its FC or TS row.

To record a run as evidence, as the milestones did, use the catalogue script. It runs the tests that docs/17 names for each row, N times in a row, and writes a new file in `docs/evidence/` (it never overwrites one):

```bash
python3 scripts/fc_evidence.py --runs 3 --label scenarios FC-06 FC-07 FC-09 FC-15 FC-19 FC-20 FC-29 FC-33 TS-003 TS-005 TS-012
```

### 2.2 For the by-hand tests on AWS

**The AWS stack was destroyed on 21 Dec 2026** ([evidence](evidence/aws-destroy-2026-12-21.md)). Part B of each scenario needs it built again first: run `deploy.yml` (first row below). A rebuilt stack starts with an empty hub database and a freshly seeded mock ERP, so the ERP IDs linked to the Salesforce records below may differ: read them with `scripts/hub-api.sh GET '/sync-records?sfId=<id>'` before you start. Part A (the automated tests) needs no AWS.

| Need | How | Check |
|---|---|---|
| The stack deployed | `deploy.yml` with `rollout=true` | `curl -fsS https://<your-domain>/healthz` prints `{"status":"UP"}` |
| Salesforce CLI logged in to the org as a user with a SyncBridge Monitor permission set (Admin for SCN-12, Operator or Admin for the others) | `sf org login web --alias syncbridge` | `scripts/hub-api.sh GET /status` prints `HTTP 200` |
| AWS CLI logged in to the stack's account | `export AWS_PROFILE=syncbridge`, then `aws login` | `scripts/erp-admin.sh GET /erp/admin/stock` prints the stock and `HTTP 200` |
| `jq` and `python3` | your package manager | |

**The AWS login goes stale after 12 hours.** When it does, every SSM command comes back `AccessDenied` on the host, even `echo`. Run `aws login` again. The demo hit this on 17 Dec, and it happened again on 20 Dec while this guide was written. `scripts/erp-admin.sh` reports it as `SSM command Failed`, and `aws ssm get-command-invocation … --query StatusDetails` shows `AccessDenied`.

**Demo records used below** (synthetic):

| Record | Salesforce | ERP |
|---|---|---|
| Account "Demo Pumps Pvt Ltd (synthetic)", 36 Quiet Lane, Pune, MH 411019, IN | `<accountId>` | customer `C-000045` |
| Centrifugal pump 100, ₹12,500 | Product2 with `ProductCode` `SKU-PUMP-100` | `P-000101` |
| Gate valve 20 mm, ₹1,800 | `SKU-VALVE-020` | `P-000102` |
| Mechanical seal 5, ₹250, **6 in stock** (the out-of-stock path) | `SKU-SEAL-005` | `P-000103` |

### 2.3 The ERP helper: `scripts/erp-admin.sh`

The mock ERP listens only on the Compose host (port 8090), and the security group admits only 80 and 443. The helper sends one HTTP call to it through SSM Run Command. On the host, it reads the ERP API key from Parameter Store and adds the `X-ERP-Api-Key` header. The key never reaches your machine and is never printed.

```bash
scripts/erp-admin.sh GET /erp/admin/stock                                   # ERPADM-11 stock and holds
scripts/erp-admin.sh GET '/erp/v1/orders?externalRef=006…'                  # the ERP order for an Opportunity
scripts/erp-admin.sh GET /erp/v1/customers/C-000045                         # the demo customer and its version
scripts/erp-admin.sh GET '/erp/admin/events?limit=10'                       # ERPADM-12 recent ERP events
scripts/erp-admin.sh GET /erp/admin/faults                                  # ERPADM-02 fault rules (should be empty)
```

Each call prints the ERP's JSON answer and then `HTTP <code>`. `DELETE /erp/admin/faults` (ERPADM-03) removes every fault rule, so keep it ready whenever you arm one.

### 2.4 The hub helper: `scripts/hub-api.sh`

The hub's ops-api accepts only tokens signed by the org. So this helper calls it the way the Sync Monitor does: anonymous Apex calls `SyncMonitorController`, whose Named Credential signs a two-minute token for your Monitor role. The controller's route table and role checks apply, so a viewer cannot change anything.

```bash
scripts/hub-api.sh GET /status                                       # API-01 backlogs, DLQ, conflicts, circuit, governor, flows
scripts/hub-api.sh GET '/sync-records?sfId=<accountId>'       # API-05 the record's hub ID, ERP ID, status, version
scripts/hub-api.sh GET /sync-records/<hub-id>/timeline               # API-36 every event, attempt and write for the record
scripts/hub-api.sh GET '/sagas?businessKey=006…'                     # API-11 the order saga of an Opportunity
scripts/hub-api.sh DRY POST /sync-records/<hub-id>/resync '{"direction":"SF_TO_ERP"}'   # dry run: writes nothing
scripts/hub-api.sh PUT /flows/erp-dispatch/state '{"state":"PAUSED","expectedVersion":2}' 'Guide: pause ERP dispatch'   # a change: see SCN-05
```

Each call prints `HTTP <code>` and the JSON. A change (`POST` or `PUT`) needs a reason of 10 to 500 characters and gets a new Idempotency-Key. When the controller or the hub refuses a call (a wrong path, a role that is too low, or a stale `expectedVersion`), anonymous Apex cannot show the message. The helper then says `refused:`; re-read the state, or try the same action in the Sync Monitor app to see why. The Sync Monitor app (Lightning, tab "Sync Monitor") shows all of this too, and the recorded demo used it for pause, replay, conflicts and repairs.

### 2.5 Salesforce changes: anonymous Apex

Salesforce changes are made with anonymous Apex, run as you:

```bash
sf apex run --target-org syncbridge --file /path/to/change.apex
```

Run a change and a `hub-api.sh` call separately: Apex cannot make a callout after a change in the same run. Lightning works as well; the demo set the stage to Closed Won there.

To create a draft Opportunity (`draft.apex`), change the SKU and quantity to suit the scenario:

```apex
PricebookEntry pe = [SELECT Id, UnitPrice, Pricebook2Id FROM PricebookEntry
                     WHERE Product2.ProductCode = 'SKU-PUMP-100' AND Pricebook2.IsStandard = true AND IsActive = true LIMIT 1];
Opportunity o = new Opportunity(Name = 'Guide: 2 pumps (synthetic)', AccountId = '<accountId>',
        StageName = 'Prospecting', CloseDate = Date.today().addDays(7), Pricebook2Id = pe.Pricebook2Id);
insert o;
insert new OpportunityLineItem(OpportunityId = o.Id, PricebookEntryId = pe.Id, Quantity = 2, UnitPrice = pe.UnitPrice);
System.debug(LoggingLevel.ERROR, 'OPPORTUNITY ' + o.Id);
```

The Opportunity ID is on the `USER_DEBUG` line. To win it (`win.apex`):

```apex
update new Opportunity(Id = '006…', StageName = 'Closed Won');
```

To change the Account's street (`street.apex`):

```apex
update new Account(Id = '<accountId>', ShippingStreet = '37 Quiet Lane');
```

To read the sync fields (the Monitor permission sets can read them):

```bash
sf data query --target-org syncbridge -q "SELECT StageName, SB_Sync_Status__c, SB_ERP_Order_Id__c, SB_ERP_Order_Status__c, SB_Sync_Message__c FROM Opportunity WHERE Id = '006…'"
sf data query --target-org syncbridge -q "SELECT ShippingStreet, ShippingStateCode, ShippingCountryCode, SB_Sync_Status__c FROM Account WHERE Id = '<accountId>'"
```

### 2.6 Before each by-hand scenario

1. `scripts/hub-api.sh GET /status`. Expect every `backlogs` value 0, `dlq.open` 0, `conflicts.open` 0, each listener channel `ACTIVE`, `governor.state` `NORMAL` and every flow `RUNNING`. `erpCircuit` lists a hub process only while its ERP breaker is not `CLOSED`, so expect no entry whose `instance` is the running process (the same value as `listener.leader`). On 20 Dec 2026 it still listed a `HALF_OPEN` entry from a hub process that stopped on 17 Dec; ignore entries for other instances (a known gap, not yet fixed).
2. `scripts/erp-admin.sh GET /erp/admin/faults`. Expect an empty list.
3. Hub logs, if something looks wrong: `aws logs tail /syncbridge/demo/hub --since 10m --format short`.

Afterwards, put the records back as you found them (each scenario says how), and delete test Opportunities. Deleted ones go to the Recycle Bin, and reconciliation leaves them alone (FC-52).

## 3. Scenarios

### SCN-01 · A won deal becomes an ERP order

**What it proves.** A draft alone creates nothing. Closed Won publishes `SB_Order_Submitted__e`, and the hub's order saga runs five steps: ensure customer, create order, reserve stock, confirm, write back. The result is exactly one ERP order, and Salesforce shows `SYNCED` with the order number.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='OrderSagaIT,OrderStateRulesIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `OrderSagaIT.workedExampleBecomesSo000123AndSalesforceShowsSynced` (TS-001): the worked example becomes `SO-000123`, with totals in integer paise, and Salesforce shows `SYNCED`.
- `OrderSagaIT.unmappedProductFailsValidationWithoutErpCalls` (TS-002): a product with no ERP ID fails before any ERP call.
- `OrderStateRulesIT` (TS-007, TS-008, TS-009): moving the stage, or changing the amount, after the win opens a case instead of a silent change, and deleting an Account deletes nothing in the ERP.

Optional Salesforce side, in the org (the test data is rolled back): `sf apex run test --target-org syncbridge --class-names OrderSubmissionPublisherTest --result-format human --wait 10`. It checks that one event is published per won Opportunity, after commit (TS-021, TS-022).

**B · By hand on AWS** (recorded 16 Dec).

1. Create a draft with `draft.apex` (2 × `SKU-PUMP-100`). *Expect:* `scripts/hub-api.sh GET '/sagas?businessKey=<opp>'` returns no items, because a draft sends nothing.
2. Win it with `win.apex`.
3. `scripts/hub-api.sh GET '/sagas?businessKey=<opp>'`. *Expect, within a few seconds:* `status` `COMPLETED` and `pivotPassed` true. `GET /sagas/<saga-id>` shows the five steps, each `SUCCEEDED` on attempt 1.
4. Query the Opportunity (§2.5). *Expect:* `SB_Sync_Status__c` `SYNCED`, `SB_ERP_Order_Id__c` `SO-…` and `SB_ERP_Order_Status__c` `CONFIRMED`.
5. `scripts/erp-admin.sh GET '/erp/v1/orders?externalRef=<opp>'`. *Expect:* one order with status `CONFIRMED` and total 2,500,000 paise (₹25,000). `GET /erp/admin/stock` shows 2 more pumps `reserved`.

*Recorded:* Closed Won to saga `COMPLETED` took 3.3 s.

**Clean up.** Keep the order for SCN-02, or delete the Opportunity. The ERP order stays; the mock ERP has no delete.

### SCN-02 · Ship an order

**What it proves.** Confirmation holds stock and shipping consumes the hold, while delivery only moves the status. Each ERP status reaches Salesforce, and the change event that the hub's own write causes in Salesforce is recognised as an echo and not sent back.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ErpEventsIT,EchoSuppressionIT' -Dfailsafe.failIfNoSpecifiedTests=false
./mvnw -B -ntp -pl mock-erp verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='OrderContractIT#fulfilmentMovesForwardAndShippingConsumesTheReservation+confirmationNeedsAHeldReservationAndEmitsAStatusEvent' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `ErpEventsIT.fulfilmentPickingShippedDeliveredReachesSalesforce` (TS-003) and `aStatusWriteAlsoRefreshesTheOpportunitysLastSyncTime` (FC-45).
- `EchoSuppressionIT.ownWriteDoesNotLoop` (FC-27): the hub's own write does not loop.
- Mock ERP `OrderContractIT`: confirmation needs a held reservation; status only moves forward; shipping consumes the reservation.

**B · By hand on AWS** (recorded 16 Dec). Use the order from SCN-01: its ERP ID is in `SB_ERP_Order_Id__c`.

1. `scripts/erp-admin.sh POST /erp/admin/orders/SO-…/fulfilment '{"status":"PICKING"}'` (ERPADM-04). *Expect:* HTTP 200 and status `PICKING`; stock does not change yet.
2. Repeat with `SHIPPED`. *Expect:* the answer shows the reservation `CONSUMED`. In `GET /erp/admin/stock`, the pumps' `onHand` and `reserved` both drop by 2.
3. Repeat with `DELIVERED`. *Expect:* stock does not change.
4. Query the Opportunity. *Expect:* `SB_ERP_Order_Status__c` `DELIVERED` and `SB_Sync_Status__c` `SYNCED`.
5. `scripts/hub-api.sh GET '/sync-records?sfId=<opp>'`, then `GET /sync-records/<hub-id>/timeline`. *Expect:* for each status, an ERP `STATUS_CHANGED` received, a Salesforce write `SUCCEEDED`, and then a Salesforce change event processed with status `ECHO`, which means it was not sent back.
6. Try moving backwards: `{"status":"PICKING"}` again. *Expect:* `409 invalid-state`.

*Recorded:* ERP event to Salesforce field took 0.9 s.

### SCN-03 · Out of stock

**What it proves.** Reservation comes before confirmation, which is the saga's pivot. A shortage fails the reservation permanently, the saga cancels the draft ERP order (compensation), and Salesforce shows `FAILED` with the reason. Nothing is retried, because a shortage is a business answer, not an outage.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='OrderCompensationIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `outOfStockCancelsOrderAndReportsReason` (FC-19): the order is cancelled and the reason reported.
- `failedCompensationEscalatesAndResumesOnRetry` (FC-34): if the cancellation itself fails, the saga goes to `NEEDS_ATTENTION` and resumes on retry.
- `forcedCompensationAfterThePivotIsRefused` and `failureAfterThePivotNeverCompensates` (INV-04): a saga is never compensated after its pivot.

**B · By hand on AWS** (recorded 17 Dec; repeated through the console on 20 Dec).

1. `scripts/erp-admin.sh GET /erp/admin/stock`. *Expect:* `P-000103` (seals) with 6 available. If not, set it with `scripts/erp-admin.sh PUT /erp/admin/stock/P-000103 '{"onHand":6}'` (ERPADM-07; refused if below `reserved`).
2. Create a draft with 10 × `SKU-SEAL-005`, then win it.
3. `scripts/hub-api.sh GET '/sagas?businessKey=<opp>'`. *Expect:* `status` `COMPENSATED`, `pivotPassed` false, and `failureReason` `ERP_OUT_OF_STOCK: Insufficient stock for SKU-SEAL-005 (requested 10, available 6)`.
4. Query the Opportunity. *Expect:* `SB_Sync_Status__c` `FAILED`, `SB_ERP_Order_Status__c` `CANCELLED`, and a message naming the cancelled ERP order. `SB_ERP_Order_Id__c` stays empty (by design).
5. `scripts/erp-admin.sh GET '/erp/v1/orders?externalRef=<opp>'`. *Expect:* status `CANCELLED`. Stock is unchanged: no hold was made.

*Recorded:* event to the end of compensation took 3.7 s.

### SCN-04 · Address in both directions

**What it proves.** Both systems can edit the shipping address. A Salesforce edit reaches the ERP as a conditional update (`If-Match` with the ERP version). An ERP edit reaches Salesforce. In each direction, the event that the hub's own write causes on the other side is recognised and not sent back. State and country travel as ISO codes (`MH`, `IN`).

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='AddressSyncIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `salesforceAddressEditReachesTheErpWithIfMatch` (TS-005).
- `erpAddressEditReachesSalesforceAndItsCdcEchoIsSuppressed` (TS-006).
- `aSalesforceEditCarryingOnlyTheChangedPartsSendsTheWholeAddress` (FC-47).
- `staleIfMatchIsResentWithTheCurrentVersionWhenTheErpAddressDidNotChange`.
- `ensureCustomerOutcomeLinksTheAccountAndSeedsTheBase`.

**B · By hand on AWS** (recorded 17 Dec; repeated through the console on 20 Dec).

1. Note the ERP customer: `scripts/erp-admin.sh GET /erp/v1/customers/C-000045` (street and `version`).
2. **Salesforce to ERP:** run `street.apex` with "37 Quiet Lane". *Expect, within about 2 s:* the ERP customer has street "37 Quiet Lane" and its version is one higher. The record timeline shows the Account change `APPLIED` ("only SALESFORCE changed since the base"), the `UpsertCustomerAddress` command published, and the ERP's `ADDRESS_CHANGED` processed as `ECHO`.
3. **ERP to Salesforce:** `scripts/erp-admin.sh PATCH /erp/admin/customers/C-000045 '{"shippingAddress":{"street":"36 Quiet Lane","city":"Pune","state":"MH","postalCode":"411019","country":"IN"}}'` (ERPADM-05). *Expect, within about 2 s:* the Account shows `ShippingStreet` "36 Quiet Lane", `ShippingStateCode` `MH`, `ShippingCountryCode` `IN` and `SB_Sync_Status__c` `SYNCED`. The timeline shows the Salesforce change event caused by the hub's write as `ECHO`.
4. `scripts/hub-api.sh GET /status`. *Expect:* `conflicts.open` 0.

*Recorded:* Salesforce to ERP took 1.7 s from receipt; ERP to Salesforce took 1.1 s.

**Clean up.** Step 3 already put the street back to "36 Quiet Lane".

### SCN-05 · Pause and resume

**What it proves.** An operator can pause the flow `erp-dispatch`, for example for ERP maintenance. The hub still takes in and applies Salesforce changes, and its commands wait in SQS. On resume, each waiting command reaches the ERP once. The flow row records who changed it, when and why.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ErpCommandConsumerIT#pausedErpDispatchReceivesNothing,OpsFlowPauseIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `ErpCommandConsumerIT.pausedErpDispatchReceivesNothing`: while `erp-dispatch` is paused, the ERP receives nothing.
- `OpsFlowPauseIT.pausedWritesAccumulateAndDrainInOrderOnResume` (TS-013): pausing `sf-write` holds the writes, and resuming drains them in order.

**B · By hand on AWS** (recorded 17 Dec).

1. `scripts/hub-api.sh GET /flows`. Note the `version` of `erp-dispatch` (2 on 20 Dec 2026).
2. Pause it: `scripts/hub-api.sh PUT /flows/erp-dispatch/state '{"state":"PAUSED","expectedVersion":2}' 'Guide: ERP maintenance window'`. *Expect:* HTTP 200, `state` `PAUSED`, `version` 3.
3. Run `street.apex` with "38 Quiet Lane".
4. After about 10 s: `scripts/hub-api.sh GET /status`. *Expect:* `backlogs.erpCommandsVisible` 1. `scripts/erp-admin.sh GET /erp/v1/customers/C-000045` still shows the old street and version.
5. Resume: `scripts/hub-api.sh PUT /flows/erp-dispatch/state '{"state":"RUNNING","expectedVersion":3}' 'Guide: maintenance finished'`. *Expect:* within about 1 s the ERP customer shows "38 Quiet Lane" with its version one higher (one event, not two). `/status` shows `erpCommandsVisible` 0.
6. `scripts/hub-api.sh GET /flows`. *Expect:* `changedBy` is your user, with your reason and the time.

*Recorded:* the command reached the ERP 0.28 s after the resume.

**Clean up.** Run `street.apex` with "36 Quiet Lane". Check that every flow is `RUNNING`.

### SCN-06 · Retry exhaustion and replay

**What it proves.** A command that keeps failing with a temporary error is retried with back-off, then moved to the dead-letter queue (DLQ) after 10 deliveries, and the alarm ALR-01 fires. The operator removes the cause and replays it. The replay reuses the **original command ID**, so the ERP can recognise work it has already applied. A permanent error or a malformed message goes to the DLQ at once.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='DlqReplayIT,PoisonMessageIT,PermanentErpErrorIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `DlqReplayIT.replayOfAppliedCommandIsHarmless` (FC-29): replaying a command the ERP already applied has no second effect.
- `DlqReplayIT.replayOfAWaitingStepResumesTheSaga`: replaying a saga step lets the saga continue.
- `DlqReplayIT.discardNeedsAReasonAndIsAudited`.
- `PoisonMessageIT.malformedMessageIsDeadLetteredAtOnce` (FC-23).
- `PermanentErpErrorIT.permanentFailureSkipsRetries` (FC-24).

**B · By hand on AWS** (recorded 17 Dec). **This changes the AWS stack; get the owner's approval for the run first.** With the default back-off (30 s, 2 min, 10 min, then 30 min), reaching the DLQ takes about 3 h 15 min, so the demo shortened the delays for the run only:

```bash
aws ssm put-parameter --name /syncbridge/demo/syncbridge/erp/commands/retry-delays --type String --value 5s,5s,5s,5s
```

Then restart the hub on the host (SSM Run Command with `cd /opt/syncbridge/deploy/compose && docker compose restart hub`) and wait until `/healthz` says `UP`.

1. Arm the fault (ERPADM-01): `scripts/erp-admin.sh POST /erp/admin/faults '{"endpointPattern":"/customers/*/shipping-address","httpMethod":"PUT","faultType":"HTTP_500","ttlSeconds":3600}'`. *Expect:* HTTP 201 and the rule.
2. Run `street.apex` with "21 Demo Replay Street".
3. Over about a minute, `scripts/hub-api.sh GET /status` shows an `erpCircuit` entry for the running process (`instance` = `listener.leader`) going `OPEN`, then `dlq.open` 1. `scripts/hub-api.sh GET '/dlq-messages?status=NEW'` shows one `UpsertCustomerAddress`, group `customer:<accountId>`, `lastFailureCode` `ERP_5XX`. Note its `id` and `commandId`.
4. Remove the cause: `scripts/erp-admin.sh DELETE /erp/admin/faults`. *Expect:* HTTP 204.
5. Preview, then replay:

   ```bash
   scripts/hub-api.sh DRY POST /dlq-messages/<id>/replay '{}'
   scripts/hub-api.sh POST /dlq-messages/<id>/replay '{}' 'Guide: fault removed, replaying'
   ```

   *Expect:* the dry run says `allowed` true, and the replay answers HTTP 202 `REPLAY_REQUESTED`.
6. *Expect, within a second:* the ERP customer has "21 Demo Replay Street". `GET /dlq-messages/<id>` shows `REPLAYED`. The timeline shows the command with the **same command ID** as in step 3. `/status` shows `dlq.open` 0, and ALR-01 clears within about 10 minutes.

*Recorded:* 10 deliveries took about a minute; the replay reached the ERP in 0.18 s.

**Clean up.** `aws ssm delete-parameter --name /syncbridge/demo/syncbridge/erp/commands/retry-delays`, restart the hub again so the default delays apply, check that `GET /erp/admin/faults` is empty, and run `street.apex` with "36 Quiet Lane".

### SCN-07 · Concurrent address edits

**What it proves.** When both systems change the same address within the 2 s tolerance, the hub cannot tell which is newer. It opens a conflict case with both values and the common base, and writes nothing to either side until an operator decides. The decision is then written to both sides.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=ConflictResolverTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='AddressConflictIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `concurrentEditsOpenCaseAndWriteNothing` and `concurrentEditsArrivingErpFirstWithdrawTheQueuedSalesforceWrite` (FC-20): concurrent edits open a case and nothing is written, in either arrival order.
- `operatorTakesErpAndOnlySalesforceIsWrittenOnce` and `operatorTakesSalesforceSendsOneErpCommandWithTheCurrentVersion`: each choice writes the other side once.
- `aSalesforceEditTheHubsWriteOverwroteOpensACaseInsteadOfBeingLost` (FC-50): found on AWS.
- `staleOrIncompleteResolutionsAreRefused`.
- `ConflictResolverTest`: the policy rules as unit tests.

**B · By hand on AWS** (recorded 17 Dec). The two edits must land within 2 s of each other. An SSM call takes a few seconds to start, so start the ERP edit in the background and make the Salesforce edit right after it:

```bash
scripts/erp-admin.sh PATCH /erp/admin/customers/C-000045 '{"shippingAddress":{"street":"35 Warehouse Gate Road","city":"Pune","state":"MH","postalCode":"411019","country":"IN"}}' &
sleep 2; sf apex run --target-org syncbridge --file street.apex     # with "34 Sales Office Road"
wait
```

1. `scripts/hub-api.sh GET /conflicts`. *Expect:* one `OPEN` case for the Account, with the Salesforce value, the ERP value, the base and the skew in milliseconds. Note its `id` and `version`.
   - If no case opened, the edits were more than 2 s apart, and the later one simply won. The timeline gives the gap ("changes N ms apart"). Change the `sleep` and try again; the demo needed two attempts.
2. While the case is open, *expect* no ERP command and no Salesforce write for the address (timeline).
3. Decide: `scripts/hub-api.sh POST /conflicts/<id>/resolution '{"resolution":"TAKE_SALESFORCE","expectedVersion":0}' 'Guide: sales confirmed the office address'`. `expectedVersion` is the case's `version` from step 1 (0 for a new case). Use `TAKE_ERP` for the other choice.
4. *Expect, within about 1 s:* both systems hold the chosen street, the Account is `SYNCED`, the case is `RESOLVED`, and `/status` shows `conflicts.open` 0.

*Recorded:* the edits were 40 ms apart, and the decision reached both sides in 0.9 s.

**Clean up.** Run `street.apex` with "36 Quiet Lane".

### SCN-08 · Silent price drift

**What it proves.** Some changes happen with no event at all. Reconciliation compares both systems directly and finds them. It skips records changed in the last 15 minutes, which may still be in flight. An ERP-owned field, the price, is repaired automatically and verified by a re-read. A two-way field, the address, is shown to an operator and repaired only through a conflict case.

**A · Automated.**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ReconciliationIT,ReconciliationDriftIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `plantedPriceMismatchIsAutoRepairedAndVerified` (TS-012): a planted price mismatch is repaired and verified.
- `inFlightRecordsAreSkipped`: records changed recently are left for a later run.
- `repairOverwrittenBeforeTheReReadEndsRepairFailed` (TS-029).
- `failedExtractionEndsTheRunFailedWithoutRepairs`.
- `anOrderWhoseOpportunityWasDeletedIsNotWrittenBackToSalesforce` (FC-52).
- `silentErpEditIsFoundAndNotAutoRepaired` (FC-35).
- `anAccountInSyncIsNotReportedWhenSalesforceHasStateAndCountryPicklists` (FC-51).

**B · By hand on AWS** (recorded 17 Dec). This takes at least 15 minutes, because of the settle window.

1. Note the current values: `scripts/erp-admin.sh GET /erp/v1/prices/P-000102:INR` (₹1,800 is `180000`) and the ERP customer.
2. Make two silent edits (ERPADM-08: the ERP row and its version change, and no event is sent):

   ```bash
   scripts/erp-admin.sh PATCH /erp/admin/silent/price/P-000102:INR '{"field":"unitPriceMinor","value":195000}'
   scripts/erp-admin.sh PATCH /erp/admin/silent/customer/C-000045 '{"field":"shippingAddress","value":{"street":"39 Quiet Lane","city":"Pune","state":"MH","postalCode":"411019","country":"IN"}}'
   ```

   *Expect:* HTTP 200 for each. Salesforce does not change.
3. Run reconciliation at once: `scripts/hub-api.sh POST /reconciliation-runs '{"scope":["account","price"]}' 'Guide: drift check, first run'`. *Expect:* HTTP 202 with a run ID. `GET /reconciliation-runs/<run>` shows `COMPLETED`, with both records skipped as in flight and 0 diffs.
4. After 15 minutes, run it again. *Expect:* two `FIELD_MISMATCH` diffs in `GET /reconciliation-runs/<run>/diffs`.
   - The price diff has `repairAction` `WRITE_TO_SALESFORCE`. It is repaired automatically, and a few seconds later its status is `REPAIRED`. The standard price book entry in Salesforce shows ₹1,950.
   - The address diff stays `OPEN` with both values and `autoRepairable` false.
5. Repair the address diff: `scripts/hub-api.sh POST /reconciliation-diffs/<diff>/repair '{}' 'Guide: operator reviews the address'`. *Expect:* a conflict case opens. Resolve it with `TAKE_ERP` as in SCN-07. *Expect:* Salesforce shows "39 Quiet Lane", and the diff ends `REPAIRED` after verification.

*Recorded:* the second run took 1.4 s; the price was verified 9 s after its repair.

**Clean up.** Put the price back with `scripts/erp-admin.sh PUT /erp/admin/prices/P-000102:INR '{"listPriceMinor":180000}'` (ERPADM-10; this one sends an event, so Salesforce follows). Put the street back with ERPADM-05 as in SCN-04, step 3.

### SCN-09 · ERP outage

**What it proves.** When the ERP is down, the circuit breaker opens. The hub stops taking commands from SQS, so they wait there without using up their delivery count, and nothing is dead-lettered. When the ERP is back, the breaker half-opens, closes, and every waiting order completes once.

**A · Automated** (the proof so far).

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ErpOutageIT,ErpFlakinessIT,ErpTimeoutIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `ErpOutageIT.outageStopsPollingAndResumesWithoutDlq` (FC-06). Toxiproxy cuts the ERP while six orders wait. The test checks that the circuit opens and polling stops; that the commands wait in the queue and the ERP sees no more calls; that once the ERP is back all six sagas complete with one customer and six orders; that the DLQ stays empty; and that the circuit closes again.
- `ErpFlakinessIT.thirtyPercent500sStillCompleteAllOrdersOnce` (FC-04): with 30% of ERP calls failing, every order still completes once.
- `ErpTimeoutIT.timeoutsRetryWithSameIdempotencyKey` (FC-05): a slow ERP is retried with the same key.

**B · By hand on AWS.** Not run by hand yet. It needs an ERP fault rule, so get the owner's approval first (§1). The breaker opens after at least 10 counted calls, of which at least half fail (docs/12 §3.3). One order makes 3 calls per delivery, and deliveries are 30 s, 2 min and then 10 min apart. So with one order the breaker opens only on the fourth delivery, about 13 minutes in; win four drafts together to open it within seconds. These timings come from the settings and have not been measured.

1. Create four drafts (1 × `SKU-VALVE-020` each).
2. Arm an outage that expires by itself: `scripts/erp-admin.sh POST /erp/admin/faults '{"endpointPattern":"/**","faultType":"HTTP_503","ttlSeconds":900}'`.
3. Win the four drafts.
4. `scripts/hub-api.sh GET /status`. *Expect:* an `erpCircuit` entry for the running process `OPEN`, `backlogs.erpCommandsVisible` above 0, `dlq.open` 0, and sagas `RUNNING`.
5. End the outage: `scripts/erp-admin.sh DELETE /erp/admin/faults`.
6. *Expect:* within about 30 s the breaker half-opens, and after 3 good trial calls it closes, so the running process's `erpCircuit` entry goes away. Within a few minutes, each saga is `COMPLETED` and each Opportunity is `SYNCED`. `GET /erp/v1/orders?externalRef=<opp>` returns one order per Opportunity, and `dlq.open` stays 0.

**Clean up.** Check that `GET /erp/admin/faults` is empty. Delete the four Opportunities.

### SCN-10 · Lost response after commit

**What it proves.** The ERP can do the work and commit it, and then lose its reply. The hub sees a timeout, so it cannot tell whether the order exists. It retries with the **same Idempotency-Key** (the command ID), and the ERP returns the stored result instead of creating a second order.

**A · Automated** (the proof so far).

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='ErpLostReplyIT,OrderSagaCrashIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `ErpLostReplyIT.committedButLostReplyIsRecoveredByIdempotencyKey` (FC-33). The fake ERP commits and then drops the reply for both order creation and reservation. The test checks that there is exactly one order and one reservation, that each call was made twice with the same key, and that all five saga steps `SUCCEEDED`.
- `OrderSagaCrashIT.killAtEachStepProducesExactlyOneOrder` (FC-01): the hub is killed at each saga step, and one order results every time.

**B · By hand on AWS.** Not run by hand yet. It needs an ERP fault rule, so get the owner's approval first (§1).

1. Create a draft (1 × `SKU-VALVE-020`).
2. Arm a lost reply for the next order creation only: `scripts/erp-admin.sh POST /erp/admin/faults '{"endpointPattern":"/orders","httpMethod":"POST","faultType":"COMMIT_THEN_DROP","remainingCount":1}'` (`COMMIT_THEN_DROP` commits the work and its idempotency record, then closes the connection).
3. Win the draft.
4. *Expect:* the saga `COMPLETED`, and `GET /erp/v1/orders?externalRef=<opp>` returns **one** order. In the record timeline, the create-order step shows a retried call. `GET /erp/admin/faults` is empty, because the rule was used up.

**Clean up.** Delete the Opportunity.

### SCN-11 · Duplicate and late events

**What it proves.** Messages can arrive more than once: SQS and the Salesforce Pub/Sub API deliver at least once. The hub's inbox keys each event by its source and event ID, so a copy is stored once and does nothing. An event for an older version that arrives after a newer one is marked stale and does not move the record backwards. Two order events for one Opportunity start one saga.

**A · Automated** (the proof so far; the only proof for late events).

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='InboxDedupIT,OrderIntakeIT,ListenerCrashIT,ErpEventOrderingIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `InboxDedupIT.sameEventIdTwiceIsStoredOnce` (FC-07).
- `OrderIntakeIT.twoOrderEventsForOneOpportunityStartOneSaga` (FC-08).
- `ListenerCrashIT.redeliveryAfterCrashInsertsNothingNew` (FC-03).
- `ErpEventOrderingIT.olderVersionAfterNewerIsStale` (FC-09) and `aStatusThatWouldMoveBackwardsIsStaleEvenWithANewerVersion`: status never moves backwards.

**B · By hand on AWS: duplicates only.** Not run by hand yet. ERPADM-06 re-sends an event the hub has already seen, so it shows deduplication. A late event that the hub has *not* seen yet cannot be made this way; the automated test covers it.

1. `scripts/erp-admin.sh GET '/erp/admin/events?limit=10'`. Pick the newest `ADDRESS_CHANGED` event of `C-000045` and note its `id`.
2. Note the record's timeline summary: `scripts/hub-api.sh GET /sync-records/<account-hub-id>/timeline` (`summary.duplicatesBlocked`).
3. Send it again twice: `scripts/erp-admin.sh POST /erp/admin/events/<id>/redeliver '{"copies":2,"outOfOrder":false}'`. *Expect:* HTTP 202.
4. *Expect:* the Account does not change and no command goes to the ERP. In the timeline, `duplicatesBlocked` should be 2 higher, and no new `PROCESSED` entry appears for that event.

### SCN-12 · Quota pressure

**What it proves.** SyncBridge may use only its share of the org's daily API calls (50% by default). As the share runs low, the governor protects live work. Below 20% of the share left, it stops background lanes (backfill and repair) and keeps live writes going (`LIVE_ONLY`). Below 5%, it pauses all Salesforce writes (`WRITES_PAUSED`). It returns to `NORMAL` only above 25%. If Salesforce answers `REQUEST_LIMIT_EXCEEDED`, everything pauses, and live work resumes first.

**A · Automated** (the proof so far).

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='GovernorLimitIT,OpsRecoveryIT#adminChangesApplyWithVersionChecks' -Dfailsafe.failIfNoSpecifiedTests=false
```

- `GovernorLimitIT.usageAtEightyFivePercentOfTheShareStopsBackfillOnly`. At 85% of the share used, the state is `LIVE_ONLY`: the live write is sent and the backfill write waits. At 97.5%, it is `WRITES_PAUSED` and even live waits. Back at 20% left, it is still `LIVE_ONLY` (hysteresis); at 40% left it is `NORMAL`, and both writes go.
- `GovernorLimitIT.limitErrorPausesAndLiveResumesFirst` (FC-15).
- `anEmptyLaneLeavesItsWritesQueuedWithoutSpendingAttempts` and `aStarvedLaneSendsItsQueuedWritesInOneCallWhenATokenArrives` (FC-37).
- `tokensRefillByDatabaseTimeUpToCapacity`.
- `OpsRecoveryIT.adminChangesApplyWithVersionChecks`: an admin's share change needs the current version and is audited.

**B · By hand on AWS.** Not run by hand yet. This needs the Monitor **Admin** permission set. It changes only the hub's own budget, not Salesforce's limits.

1. `scripts/hub-api.sh GET /governor`. Note `version`, `sharePercent` (50), `observed.used` and `observed.max`. Work out the used percentage u = used ÷ max × 100. On 20 Dec 2026 it was 2,135 ÷ 15,000, about 14.2%.
2. Choose a share that leaves between 5% and 20% of it: any whole number between u ÷ 0.80 and u ÷ 0.95, for example u ÷ 0.9 rounded up (16 for u = 14.2). **Do not go lower**, or every Salesforce write pauses.
3. `scripts/hub-api.sh PUT /governor/share '{"sharePercent":16,"expectedVersion":0}' 'Guide: quota pressure exercise'`, with your share and the `version` from step 1 (0 on 20 Dec 2026). *Expect:* HTTP 200.
4. Within 60 s (the next refresh), `GET /governor`. *Expect:* `state` `LIVE_ONLY`. In `lanes`, `LIVE` is still `acquiring` true and the background lanes are `acquiring` false. `observed.remainingOfSharePercent` is between 5 and 20.
5. Optional: run `street.apex` (a live change). *Expect:* it still reaches the ERP, and its write-back to Salesforce still goes.
6. Put it back: `scripts/hub-api.sh PUT /governor/share '{"sharePercent":50,"expectedVersion":1}' 'Guide: restore the default share'` (the version is now one higher). *Expect:* `NORMAL` within 60 s.

**Clean up.** Check `sharePercent` 50 and `state` `NORMAL`. The audit log (`GET /audit-events`) shows both changes with your reason.

## 4. Results of the automated commands on 20 Dec 2026

Each scenario's command above was run once on 20 Dec 2026, on a Mac with Docker Desktop.

## 5. What this guide does not cover

- The console. Use the [console end-to-end record](evidence/console-aws-e2e-2026-12-20.md) for that.
- A late, unseen ERP event by hand (SCN-11). Only the automated test covers it.
- Long pauses near the 14-day SQS retention, and pausing the other six flows by hand.
- The `REPLAYED_STALE` replay outcome and the admin Discard on AWS. `DlqReplayIT` covers both.
- Load and security tests. See `docs/evidence/load-aws-2026-12-17.md` and `docs/evidence/security-aws-2026-12-17.md`.
