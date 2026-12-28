# How to run and understand SyncBridge

**Status:** v0.1.0 · 21 Dec 2026
**Owner role:** anyone who wants to build, run, test or deploy SyncBridge · **Source of truth for:** nothing on its own. It strings the existing run instructions together in the order you need them; where it differs from the linked document, that document wins
**Related:** [README](../README.md) · [docs/19 infrastructure](19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · [scenario test guide](scenario-test-guide.md) · [console/README.md](../console/README.md) · [console/LIVE.md](../console/LIVE.md) · [salesforce/README.md](../salesforce/README.md)

## 0. What you can run, and what each level needs

| Level | What you get | Needs | Section |
|---|---|---|---|
| 1. Tests | Every mechanism proven: about 390 Java tests plus console and LWC tests | JDK 21, Docker | §2 |
| 2. Local system | Hub, mock ERP, PostgreSQL, queues and a fake Salesforce in Docker; drive it with `curl` | JDK 21, Docker | §3 |
| 3. Console on fixtures | The ERP app, Hub app and Playground in a browser, with simulated data | Node 24 | §4 |
| 4. Console with a real org | The console against a real Salesforce org and a local hub and ERP | Node 24, JDK 21, Docker, a Salesforce org | §5 |
| 5. Salesforce org | The trigger, fields and Sync Monitor in your org | Salesforce CLI, a Developer Edition org | §6 |
| 6. Full stack on AWS | Everything live: real events, real writes, the Sync Monitor and console online | AWS account, GitHub, the org | §7 |

Levels 1–3 need no accounts. Start there.

## 1. How the pieces fit (read once)

- A **won Opportunity** in Salesforce publishes an event. The **hub** stores it, runs an order **saga** against the **ERP** (customer, order, stock reservation, confirm) and writes the result back to Salesforce.
- The ERP's changes (shipping status, prices, products, addresses) come back through a queue and are written to Salesforce.
- Account addresses go both ways. A clash between the two sides opens a **conflict case**.
- Operators watch and repair everything through the **ops-api**. They reach it from the **Sync Monitor** inside Salesforce, from the **console**, or with `curl` and a token.

| Component | Local port | Health check |
|---|---|---|
| Hub (ops-api under `/api/v1`) | 8080 | `curl localhost:8081/actuator/health` (management port 8081) |
| Mock ERP (`/erp/v1`, `/erp/admin`) | 8090 | `curl localhost:8090/actuator/health` |
| PostgreSQL 17 | 5432 | `pg_isready` in the container |
| ElasticMQ (SQS) | 9324 | four FIFO queues created at start |
| WireMock (stands in for Salesforce) | 8089 | |
| Console (fixtures) | 5173 | |
| Console BFF (live) | 8095 | `/console/healthz` |

The whole design starts at the [documentation index](00-MASTER-DOCUMENTATION-INDEX.md).

## 2. Build and run the tests

Needs JDK 21 and a running Docker (Testcontainers starts PostgreSQL, ElasticMQ, WireMock and Toxiproxy).

```bash
./mvnw verify
```

What it does: compiles the hub and the mock ERP, runs the unit tests (Surefire) and the integration tests (Failsafe). Last full run (20 Dec 2026): 154 hub unit, 208 hub integration and 29 mock ERP tests, all passing, in about 8–10 minutes on an M1 laptop. Add `-o` to stay offline once dependencies are downloaded.

**One module, one test or a few:**

```bash
./mvnw -B -ntp -pl syncbridge-hub verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='OrderSagaIT' -Dfailsafe.failIfNoSpecifiedTests=false
```

`-Dtest` picks unit tests (`none` skips them), `-Dit.test` picks integration tests. Join several with commas, and use `Class#method` for one method. The [scenario test guide](scenario-test-guide.md) lists the exact command for each scenario.

**Evidence for failure-catalogue rows** (runs the named rows N times and writes a new file under `docs/evidence/`):

```bash
python3 scripts/fc_evidence.py --runs 3 --label my-check FC-06 FC-33
```

**Console checks** (from `console/`, Node 24 LTS):

```bash
cd console && npm ci && npm run lint && npm test && npm run build
```

Browser tests: `npx playwright install chromium --only-shell`, then `npm run e2e`.

**LWC tests** (from `salesforce/`):

```bash
cd salesforce && npm ci && npm test
```

**Docs check** (links, IDs, headers):

```bash
python3 scripts/docs_check.py
```

CI (`.github/workflows/ci.yml`) runs all of the above, plus Terraform and security scans, on every push to `main` and every PR.

## 3. Run the whole system locally

### 3.1 Start

```bash
cp .env.example .env
```

Fill `.env` with **test-only** values: five database passwords and an `ERP_API_KEY` (any random string of 16+ characters). Keep the four local values the file suggests for `SB_DOMAIN`, `HUB_IMAGE`, `ERP_IMAGE`, `DB_HOST` and `AWS_REGION`. `.env` is git-ignored; never commit it.

For the ops-api, make a test key outside the repository and put its public half in `.env`:

```bash
mkdir -p ~/.syncbridge && openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out ~/.syncbridge/test-key.pem
openssl pkey -in ~/.syncbridge/test-key.pem -pubout | tr -d '\n'
```

The second command prints the public key on one line: paste it as `SB_OPSAPI_LOCAL_PUBLIC_KEY_PEM=` in `.env`.

Build the jars and start everything:

```bash
./mvnw -DskipTests package
docker compose --env-file .env -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml up --build
```

What starts:
- **PostgreSQL** with the `syncbridge` and `erp` databases.
- **ElasticMQ** with the command and event queues and their DLQs.
- **WireMock** standing in for Salesforce's REST API.
- The **mock ERP**, which creates its schema and seeds the Northwind catalogue.
- The **hub** with profiles `local,local-auth,all`: every role in one process, accepting your test key.

Wait until both health checks in §1 return `UP`.

**What the local system cannot do:** there is no real Salesforce org, so no Salesforce events arrive and Salesforce writes go to WireMock. Drive it from the ERP side and the ops-api (§3.2). For real events, use an org (§5–§7).

### 3.2 Talk to it

**ops-api** (token valid for 5 minutes; roles `sb-viewer`, `sb-operator`, `sb-admin`):

```bash
TOKEN=$(scripts/ops-token.sh sb-operator ~/.syncbridge/test-key.pem)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/v1/status | python3 -m json.tool
```

`/status` shows backlogs, the DLQ, conflicts, the governor, flows and the last reconciliation. Other reads: `/sagas`, `/sync-records`, `/dlq-messages`, `/flows`, `/governor`, `/conflicts` ([docs/11](11-API-SPECIFICATION.md)).

A change needs a reason and an idempotency key. For example, pause the ERP dispatch flow:

```bash
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuidgen)" localhost:8080/api/v1/flows/erp-dispatch/state \
  -d '{"state":"PAUSED","reason":"local try-out of pause and resume","expectedVersion":<version from GET /flows>}'
```

Resume with `"state":"RUNNING"` and the new version. A wrong role answers 403 and a stale `expectedVersion` 409 (`conflict-changed`). Every change is audited.

**Mock ERP** (every call needs the key from `.env`):

```bash
KEY=$(grep '^ERP_API_KEY=' .env | cut -d= -f2-)
curl -s -H "X-ERP-Api-Key: $KEY" localhost:8090/erp/admin/stock
```

The admin API (`/erp/admin`) can do the following ([docs/12 §3](12-INTEGRATION-DESIGN.md)):
- fulfil orders: `POST orders/{id}/fulfilment`;
- edit customers, stock and prices;
- change data silently, with no event (to create drift);
- redeliver events;
- inject faults: `POST faults` with `HTTP_500`, `HTTP_503`, `HTTP_429`, `TIMEOUT`, `DELAY`, `DUPLICATE_EVENT`, `OUT_OF_ORDER_EVENT` or `COMMIT_THEN_DROP`.

Remove all faults with `DELETE faults`.

### 3.3 Stop

Ctrl+C, then:

```bash
docker compose --env-file .env -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml down
```

Add `-v` only if you want to delete the local databases too.

## 4. The console on fixtures (no backend)

```bash
cd console
npm ci
npm run dev
```

Open the printed loopback URL:
- **Mock ERP** at `/console/erp`: orders, picking, shipping, stock, prices, events.
- **SyncBridge Hub** at `/console/hub`: operations, record history, queues, recovery.
- **Playground** at `/console/playground`: win a synthetic deal and watch both apps.
- **Scenarios** at `/console/scenarios`: guided, isolated runs of SCN-01 to SCN-12, exportable as Markdown.

Try this: in Playground, create a draft for ten mechanical seals and choose Closed Won. Only six are in stock, so the reservation fails, the saga compensates and the Opportunity reports the failure. Then win a pump instead and ship it from the ERP app.

All data is in memory: a reload keeps it, and restarting the dev server resets it. Fixtures illustrate outcomes; they do not reproduce real timing or failures. More: [console/README.md](../console/README.md).

## 5. The console with a real Salesforce org

The BFF signs the presenter in to the org (PKCE) and talks to a **local** hub and ERP started in their own Compose project (`sb-console`). The local hub's listener and Salesforce writer stay off, so it never competes with another hub on the same org.

In short:
1. Keep two private environment files outside the checkout (mode 0600): the stack file and the app file. [console/LIVE.md](../console/LIVE.md) lists every value: org ID, ERP key, console key pair, client ID and secret of the `SyncBridge_Console` app, and the presenter username.
2. Start the stack and the BFF:

   ```bash
   ./mvnw -B -ntp package
   docker compose --env-file "$STACK_ENV" -p sb-console \
     -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml \
     -f deploy/compose/compose.console.yaml up -d --build hub mock-erp
   cd console && npm ci && npm run build && node --env-file="$APP_ENV" bff/src/main.ts
   ```

3. Open `http://localhost:8095/console/playground` and sign in with Salesforce.

Use Node 24 LTS (on Apple Silicon, an arm64 build). The org needs the console Apex endpoint, a Monitor permission set and the `SyncBridge_Console` connected app with the exact callback. Follow [console/LIVE.md](../console/LIVE.md) step by step.

## 6. Set up the Salesforce org

Needs the Salesforce CLI logged in to the org as alias `syncbridge` (`sf org login web --alias syncbridge`). **The demo org already has all of this**; do it only for a new org. Follow [salesforce/README.md](../salesforce/README.md) for the exact commands.

1. **Integration metadata:** deploy the `SB_*` fields, the platform event, the kill switch, the trigger and the integration permission set (Apex tests run in the org). Then assign `SyncBridge_Integration` to the integration user.
2. **Sync Monitor:**
   - Create the self-signed certificate `SyncBridge_OpsApi_Signing` in the org, with the private key not exportable.
   - Deploy `force-app` from a scratch copy in which the org ID and the hub's host name replace the two placeholders. Never commit those values.
   - Assign `SyncBridge_Monitor_Viewer`, `_Operator` or `_Admin` to people.
3. **Check:** as a Monitor user, run in Anonymous Apex a call to `callout:SyncBridge_OpsApi/status`, or open App Launcher → Sync Monitor. It must answer 200.
4. After any permission-set change, **restart the hub**. Salesforce fixes a session's permissions when it starts.

`salesforce.yml` in GitHub Actions runs a check-only deploy with the Apex tests.

## 7. Rebuild on AWS

The AWS stack was **destroyed on 21 Dec 2026** ([evidence](evidence/aws-destroy-2026-12-21.md)). What is still there and what has to be done again:

| Step ([docs/19 §5](19-INFRASTRUCTURE-AND-DEPLOYMENT.md#5-first-time-setup-order-dependency-sequence)) | State | Action |
|---|---|---|
| 1 Developer Edition org with CDC | Still there | none |
| 2 DuckDNS host name | Still yours | step 10 points it at the new IP |
| 3 Bootstrap (state bucket, OIDC provider, deploy role) | Still there | none |
| 4 GitHub environment `demo` and its variables | Still there | none |
| 5 Infrastructure | Gone | `deploy.yml` with `infrastructure=true`, `rollout=false` |
| 6 SNS email subscription | Gone | confirm the new subscription email |
| 7 Hub key pair, External Client App, integration user | In the org; the private key is the owner's own copy | none, if the key is kept |
| 8 SSM values | **Gone** (all parameters were destroyed) | put every value again with the AWS CLI (list in docs/19 §5 and C09 §2) |
| 9 Database roles and databases | Gone with RDS | run `deploy/db/init-roles.sql` as the RDS master user through an SSM session, with the passwords from SSM |
| 10 DNS | Old IP | set the DuckDNS name to the new Elastic IP (`public_ip` output) |
| 11 Rollout | | `deploy.yml` with `rollout=true`: images, `migrate`, Compose, Caddy certificate |
| 12–13 Org certificate and org ID in SSM | In the org; not in SSM | put `opsapi/sf-signing-cert-pem` and `opsapi/expected-issuer` again; restart the hub |
| 14 Smoke test | | `/healthz`, API-01 from the Sync Monitor, standard price book ID into SSM, an initial reconciliation |
| 15 Win a test Opportunity | | watch the trace |

To start a deploy:

```bash
gh workflow run deploy.yml --ref main -f ref=main -f infrastructure=true -f rollout=true -f allow_destroy=false
```

A deploy changes real infrastructure and costs about US$1.25 a day while running, so get the owner's approval for each run. For the AWS CLI on your machine, use `export AWS_PROFILE=syncbridge` and run `aws login` again whenever SSM calls answer `AccessDenied`: the login lasts 12 hours.

The rebuilt hub starts with an empty database: record links (Account ↔ ERP customer) are made again as records sync. The console on AWS starts only once the `console/*` SSM values are real ([C09 §2](console/C09-CONSOLE-INFRASTRUCTURE-AND-OPERATIONS.md#2-aws-demo-stack)).

**Tear down again:**

```bash
gh workflow run destroy.yml --ref main -f confirm=destroy-demo
```

It removes everything but the bootstrap. RDS keeps no snapshot. Its last check can fail for a few minutes after a clean destroy while AWS's tag listing catches up. Check with `aws ec2 describe-instances` before you worry.

## 8. Test the scenarios

The [scenario test guide](scenario-test-guide.md) covers all twelve scenarios (SCN-01 to SCN-12). For each it gives:
- **A, automated:** one Maven command and what each test checks. Needs only JDK 21 and Docker.
- **B, by hand on AWS:** numbered steps with `scripts/hub-api.sh` (the ops-api through Salesforce, as the Sync Monitor calls it) and `scripts/erp-admin.sh` (the mock ERP through SSM), the expected outcome and the clean-up.

Part B needs the AWS stack (§7). Fault rules on the AWS ERP (SCN-06, SCN-09, SCN-10) need the owner's approval: failure controls stay off on AWS by the owner's decision of 18 Dec 2026.

The recorded eight-scenario demo is in [demo-script.md](demo-script.md), with its results in [evidence/demo-2026-12-17.md](evidence/demo-2026-12-17.md).

## 9. Follow one order through the system

This is what happens when you win an Opportunity on a running stack, and where to see each step:

| # | What happens | Where to see it |
|---|---|---|
| 1 | The trigger marks the Opportunity `PENDING` and publishes `SB_Order_Submitted__e` | The Opportunity's SyncBridge section |
| 2 | The listener stores the event and moves its checkpoint in one transaction | `GET /inbox-events`; the record timeline |
| 3 | The inbox processor starts the saga and writes S1 to the outbox | `GET /sagas` → status `RUNNING` |
| 4 | The relay sends each command to the FIFO queue `order:<id>`; the ERP adapter calls the ERP with the command ID as `Idempotency-Key` | `GET /sagas/{id}`: step log with attempts |
| 5 | S1 customer → S2 order → S3 reserve → S4 confirm (pivot) | Mock ERP: the new `SO-…` order and its reservation |
| 6 | S5 writes the ERP order number and `SYNCED` to the Opportunity through the governor | The Opportunity; `GET /governor` shows the calls |
| 7 | Ship it in the ERP; the status event comes back and is written to Salesforce | Opportunity order status `SHIPPED`; no echo is sent back |

If something fails on the way, the saga retries, compensates or stops in `NEEDS_ATTENTION`, and the Sync Monitor shows why. Each failure mode and its test is in [docs/17 §4](17-TESTING-STRATEGY.md#4-failure-catalogue-and-proving-tests).

## 10. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| Tests fail at start with Docker errors | Docker is not running | Start Docker Desktop and run again |
| `docker compose up` stops with "set in .env" | A required `.env` value is empty | Fill it from `.env.example` |
| ops-api answers 401 | Token older than 5 minutes, wrong key, or `SB_OPSAPI_LOCAL_PUBLIC_KEY_PEM` not on one line | Mint a new token; check the public key in `.env`; restart the hub |
| ops-api answers 403 | The role is too low for that endpoint | Use `sb-operator` or `sb-admin` |
| Mock ERP answers 401 | Missing or wrong `X-ERP-Api-Key` | Use the `ERP_API_KEY` from `.env` |
| Console dev server will not start | Port in use, or the wrong Node | Free the port; use Node 24 LTS (`.nvmrc`) and run `npm ci` again |
| Salesforce query fails with `INVALID_FIELD` | The integration user cannot read a field (FC-54) | Check `SyncBridge_Integration`; restart the hub after a change |
| `scripts/erp-admin.sh` says "SSM command Failed" | The `aws login` is older than 12 hours | Run `aws login` again |
| `scripts/hub-api.sh` says "refused" | Wrong path, role or body, or a stale `expectedVersion` | Read the hint it prints; check the debug log in the org |
| `destroy.yml` fails on its last check | AWS's tag listing lags behind | Check the listed resources directly; they are usually gone |

More: the runbooks RB-01 to RB-15 in [docs/16 §7](16-OBSERVABILITY-AND-OPERATIONS.md#7-runbooks).
