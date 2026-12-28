# Recorded Pub/Sub events — synthetic

**Origin:** synthetic. Created on 14 Dec 2026 from the documented schemas ([docs/12 §4.3–§4.4](../../../../../docs/12-INTEGRATION-DESIGN.md#43-message-catalogue)); **not** captured from a Salesforce org. They replace T-2.6 ("record real events from the DE org") until the owner has an org; a real, scrubbed recording then goes next to these with its own origin and date.

All names, IDs and addresses are the fictional Northwind data set of the worked example. No personal data.

| File | Channel | What it contains |
|---|---|---|
| `schemas/SB_Order_Submitted__e.avsc` | `/event/SB_Order_Submitted__e` (MSG-22) | Platform event schema with the snapshot field of docs/12 §4.4 |
| `schemas/AccountChangeEvent.avsc` | `/data/AccountChangeEvent` (MSG-20) | CDC schema: `ChangeEventHeader` + `Name`, compound `ShippingAddress`, `SB_ERP_Customer_Id__c` (subset of the real schema) |
| `schemas/OpportunityChangeEvent.avsc` | `/data/OpportunityChangeEvent` (MSG-21) | CDC schema: `ChangeEventHeader` + `StageName`, `Amount`, `CloseDate`, `SB_*` fields |
| `events/order-submitted.jsonl` | MSG-22 | The worked example order (006J000000NwTrAIAV) and an out-of-stock order |
| `events/account-changes.jsonl` | MSG-20 | CREATE, an address UPDATE, one event with two `recordIds`, a DELETE |
| `events/opportunity-changes.jsonl` | MSG-21 | Stage changes up to Closed Won |

Each `events/*.jsonl` line: `{"replayId": <long>, "eventId": "<uuid>", "payload": { … }}`. Payloads are plain JSON; the gRPC fake (`fixtures/FakePubSub`) encodes them with the schema into Avro binary, unwrapping unions by picking the non-null branch.

Differences from real recordings to keep in mind: real schema IDs are opaque strings (the fake uses `<schema name>-v1`); real replay IDs are opaque bytes (the fake uses 8-byte big-endian longs); real CDC schemas have many more fields.
