# SyncBridge console

[Live mode](LIVE.md) runs on localhost port 8095. It uses presenter sign-in, real Salesforce reads and isolated local services.

## Local fixtures

Run from the repository root with Node.js 24 LTS (see `.nvmrc`) and npm. The lockfile lives in `console/`. No Salesforce credentials, Docker containers or database are needed.

```sh
cd console
npm ci
npm run dev
```

Open [Mock ERP](http://127.0.0.1:5173/console/erp), [SyncBridge Hub](http://127.0.0.1:5173/console/hub) or the [app chooser](http://127.0.0.1:5173/console/). Use the printed loopback URL. The server refuses an occupied port. Stop it with Ctrl+C.

## Try the independent workspaces

1. In **Mock ERP**, open Today, select a confirmed order, start picking and ship. Review the quantities before confirming. Check the consumed hold, inventory and outbound event. Delivery is a separate action. Under More, open Prices, Reservations or Events.
2. In **SyncBridge Hub**, select the timed-out saga in Operations. Inspect its attempts, then retry with a reason and preview. Open a transaction, follow Record history and request a resync. Under Queues inspect an eligible dead letter and compare it with the malformed event. Under Recovery review the address conflict, price difference, flows and governor.
3. For a two-tab demo, open an ERP order and follow its transaction link. Deliver in ERP and watch the linked transaction change in Hub. Each tab retains its selection.
4. In [Playground](http://127.0.0.1:5173/console/playground), create a draft for ten mechanical seals, then choose Closed Won. With the starting six seals, reservation fails, the order is cancelled and the Opportunity reports failure. Inspect S3, C2 and C0. For a successful order choose a pump instead.
5. Open [Scenarios](http://127.0.0.1:5173/console/scenarios) for repeatable, isolated exercises. Try the lost response example and export its Markdown summary. This exercise has its own dataset. Its records do not appear in the shared worklists.

## Scope and data lifetime

- The banner identifies synthetic data. One simulated admin shares an in-memory workspace across tabs. The Vite plugin handles local requests and sends change notifications. Reload retains shared records. Restarting the dev server resets them. Guided runs are ephemeral. Only use synthetic entries.
- Settings can stop a selected temporary effect after review. It preserves manual changes and business records. One-shot edits persist until changed or the server restarts. Concurrent experiments are blocked. The simulator uses fixed examples of the first fourteen mechanisms, with expiry on temporary controls. Lab cuts and recorded playback remain unavailable. There are no external calls to an org, ERP or Hub.
- The fixture engine illustrates outcomes. It does not reproduce real transport timing, network failures, concurrency, audit durability, role enforcement or governor charging. The full [console design](../docs/console/C00-CONSOLE-INDEX.md) describes the integration target. The shared schemas define development projections pending BFF contract review.
- `npm run build` produces browser assets under `web/dist/` without the fixture service. The assets require a same-origin console API and authentication for live use. No credentials or private upstream URLs belong in the frontend.

## Verification

CI runs the same checks in the `console` job. From `console/`, run `npm run lint`, `npm test`, `npm run build`, `npx playwright install chromium --only-shell` and `npm run e2e`. The browser suite starts a separate fixture process on port 5198. It checks independent routing, selected accessibility rules, cross-tab changes, recovery, sales, fulfilment and desktop layout. The automated checks exercise fixture behaviour only.
