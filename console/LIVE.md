# Local console with real backends

This window uses the existing Developer Edition org for presenter-authorised reads. If the AWS stack is running, its Hub and ERP keep processing the org's events (it was destroyed on 21 Dec 2026; `deploy.yml` builds it again). The local Hub has its own database, queues and governor. Its listener and Salesforce writer stay off. A Salesforce order ID can belong to a different ERP database, so the Playground keeps local records separate.

- [Mock ERP](http://localhost:8095/console/erp) reads the isolated catalogue, stock, customers, orders, reservations and event metadata.
- [SyncBridge Hub](http://localhost:8095/console/hub) reads local operations and recovery queues. Empty local history is expected. A shared-org window blocks recovery actions that could dispatch writes.
- [Playground](http://localhost:8095/console/playground) uses Salesforce login with the presenter’s Monitor permissions. Choose the synthetic account and opportunity. Refresh explicitly for Salesforce changes. Hub and ERP views refresh over a session-bound event stream. One observer in the BFF reads the local hub as `sb-viewer` (at most 55 reads a minute, only while a tab is open) and the isolated ERP event head, and tells each tab which views changed. A banner names any source whose last read failed.
- [Experiments](http://localhost:8095/console/hub/experiments) offers five controlled product reads to operators and admins. Select an effect and expiry, review and run it. The result shows the observed status or timeout and elapsed milliseconds. Stop removes only the returned rule ID. Native expiry covers process loss. No global clear, network cut, stock reset or AWS change is involved. The product probe does not exercise saga retries.

## Start a fresh window

Use Node 24 LTS (`.nvmrc`; on Apple Silicon an arm64 build, and run `npm ci` again after switching Node), Java 21 and Docker Compose supporting `!override`. Keep two private environment files outside the checkout with mode 0600 and set `STACK_ENV` and `APP_ENV` to their absolute paths. Use a fresh RSA key pair dedicated to the console. Keep the private key outside Git. Do not reuse the Hub integration key.

| File | Values |
|---|---|
| Both | `SF_ORG_ID` (18 characters) and a fresh `ERP_API_KEY` of at least 16 random bytes |
| Stack | Local placeholders and fresh database passwords from the root example, plus `CONSOLE_PUBLIC_KEY` with the public SPKI PEM on one line |
| App | `CONSOLE_SIGNING_KEY` (absolute PEM path), `SF_INSTANCE_URL` (exact Developer Edition My Domain origin), `SF_PRESENTER_USERNAME`, `SF_CLIENT_ID`, `SF_CLIENT_SECRET`, `CONSOLE_ISOLATED_ERP=northwind-local` only for the dedicated project below |
| Optional | `NORTHWIND_ACCOUNT_IDS` (comma-separated approved 18-character IDs), `SF_ADDRESS_CODES=true` if address picklists are enabled (they are in the demo org, whose codes the hub reads: FC-55), `SF_MULTI_CURRENCY=true` for an INR book in a multicurrency org |

Leave `CONSOLE_ISOLATED_ORG` unset. For reads without configured IDs the presenter can discover only the named synthetic accounts in the Salesforce adapter. The org must contain the console Apex endpoint, a Monitor permission set and the separate confidential SyncBridge_Console app with PKCE, openid and api scopes, and the exact callback `http://localhost:8095/console/auth/callback`. Never put OAuth settings, tokens or contacts in the frontend.

From the root, build both jars and start only the dedicated services.

```sh
./mvnw -B -ntp package
docker compose --env-file "$STACK_ENV" -p sb-console \
  -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml \
  -f deploy/compose/compose.console.yaml up -d --build hub mock-erp
cd console
npm ci
npm run build
node --env-file="$APP_ENV" bff/src/main.ts
```

Use localhost for browser requests. Only the BFF uses the loopback ERP and Hub ports 18090 and 18080. PostgreSQL and ElasticMQ stay private. Wait for both applications to finish starting. Check the console at `/console/healthz`. It checks the server process only. Run `node --env-file="$APP_ENV" bff/smoke.ts` from console only when this local ERP is idle and isolated. It reads both local services, applies the five expiring rules, probes and removes each owned rule. It does not use the org. `node --env-file="$APP_ENV" bff/observe.ts` runs the observer read-only for 40 seconds and prints its frames and read count.

Log out locally, stop the gateway and use the same Compose arguments with `stop` to retain the database. Do not delete the volume to reset allowance. The rolling counter survives restarts of this stack. The AWS governor is separate. Switching writers requires another isolation and replay review.

## On AWS (ran 18–20 Dec 2026; stack destroyed 21 Dec)

The same BFF ran beside the AWS hub as the `console` Compose profile, with `CONSOLE_DEPLOYMENT=demo`. There the AWS hub was the only writer and fault controls were off; live writes and an end-to-end test ran there, with five small findings left open ([evidence](../docs/evidence/console-aws-e2e-2026-12-20.md)). Fault controls run only against the isolated local ERP above. Settings, rollout and checks: [C09 §2](../docs/console/C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack). Optional settings for any deployment: `CONSOLE_PUBLIC_ORIGIN` (default `http://localhost:8095`), `CONSOLE_HUB_URL` and `CONSOLE_ERP_URL` (default the loopback ports above), `CONSOLE_LISTEN_HOST` (default `127.0.0.1`).
