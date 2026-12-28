# Evidence · T-2.1/T-2.2 Apex tests in the DE org · 17 Dec 2026

**Command:** `sf project deploy start --target-org syncbridge --test-level RunSpecifiedTests --tests OrderSubmissionPublisherTest --source-dir <objects, customMetadata, SyncBridge_Integration, the three classes, triggers>` (from `salesforce/`)
**Deploy:** status Succeeded, 8 tests run, 0 failures, total 7157 ms. Org: the Developer Edition org of docs/19 §5 (address not recorded). Data: synthetic, created by the tests and rolled back.

| Test | Result | Time |
|---|---|---|
| `OrderSubmissionPublisherTest.aFractionalQuantityIsSentAsItIs` | pass | 429 ms |
| `OrderSubmissionPublisherTest.aRolledBackWinPublishesNothing` | pass | 367 ms |
| `OrderSubmissionPublisherTest.editingAWonOpportunityPublishesNoSecondEvent` | pass | 424 ms |
| `OrderSubmissionPublisherTest.killSwitchOffMarksPendingButPublishesNothing` | pass | 328 ms |
| `OrderSubmissionPublisherTest.minorUnitsRoundHalfUp` | pass | 57 ms |
| `OrderSubmissionPublisherTest.snapshotCarriesTheOrderInMinorUnits` | pass | 406 ms |
| `OrderSubmissionPublisherTest.theDefaultSettingLeavesOrderEventsOn` | pass | 60 ms |
| `OrderSubmissionPublisherTest.twoHundredWinsInOneTransactionPublishTwoHundredEventsInOneCall` | pass | 5021 ms |

| Class or trigger | Lines covered | Coverage |
|---|---|---|
| `OrderSubmissionPublisher` | 91/95 | 95% |
| `OpportunityTrigger` | 3/3 | 100% |
| `OpportunityTriggerHandler` | 22/22 | 100% |

TS-021 is `twoHundredWinsInOneTransactionPublishTwoHundredEventsInOneCall`; TS-022 is `aRolledBackWinPublishesNothing` (the event is Publish After Commit: `Limits.getPublishImmediateDml()` stays 0 and the rolled-back Opportunity keeps no `PENDING` mark).

Before this run, three dry runs failed on metadata (permission-set licence name, an explicit `ApiEnabled` the licence refuses, address field permissions) and one on two test mistakes (a stage query per Opportunity, and comparing `2.5` with `2.50` as text); all were fixed before the deploy above.
