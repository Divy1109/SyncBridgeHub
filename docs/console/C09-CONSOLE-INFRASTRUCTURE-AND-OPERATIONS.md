# C09 · Console Infrastructure and Operations

**Status:** Proposed · v0.1.4 · 21 Dec 2026
**Owner role:** DevOps engineer · **Source of truth for:** how the console runs locally and on AWS, its CI job, configuration, cost, monitoring and runbooks (CRB)
**Related:** [C04 §11 configuration](C04-CONSOLE-ARCHITECTURE.md#11-configuration) · [C05 §6 changes](C05-CONSOLE-INTERFACES.md#6-changes-to-existing-systems) · [19 infrastructure](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md) · [16 operations](../16-OBSERVABILITY-AND-OPERATIONS.md)

**Available now.** Follow the [local fixture guide](../../console/README.md) for a loopback-only Vite server with synthetic records. The org, Compose and deployment procedures below apply to the proposed live implementation.

**Approved local run.** Follow [LIVE.md](../../console/LIVE.md) for the host process and loopback-bound Compose stack. The AWS demo deployment (§2) is built and awaits the owner's approval of the push, the SSM values, the org callback and the deploy run.

## 1. Local
Planned setup after approval. The console overlay must remove local host publications of ERP, administration and lab dependencies. Only expose the BFF on loopback. Test the effective Compose configuration. The commands below describe a future overlay.

```bash
./mvnw -DskipTests package
docker compose --env-file .env -f deploy/compose/compose.yaml -f deploy/compose/compose.local.yaml \
  -f deploy/compose/compose.console.yaml up
```

Adds the `console` service on `http://localhost:8095/console/`. With `-f deploy/compose/compose.lab.yaml --profile lab` it also starts Toxiproxy and points the hub's SQS, database and ERP addresses through it (CHG-08). Web development: `npm run dev -w web` serves the app with Vite on port 5173 and proxies `/console/api` and `/console/auth` to the BFF.

Direct entry and reload must work at `/console/erp/orders/{id}` and `/console/hub/transactions/{correlationId}`. Serve the app entry only for recognised UI routes. Preserve API, stream, callback and health status codes. For temporary global effects require a single isolated stack, independent host-side teardown deadline and disposable fixtures. Verify teardown after a forced BFF exit before enabling them. No Docker socket or host credentials in the BFF. Teardown cannot undo Salesforce business edits.

`.env` additions (in `.env.example` with placeholder values): `SF_CLIENT_ID`, `SF_CLIENT_SECRET`, `SF_LOGIN_URL`, `SESSION_SECRET`, `CONSOLE_ISSUER_KEY_FILE` (path to the developer's test key, outside the repository). For the hub to hear the org locally, the hub's own Salesforce settings in `.env` point at the Developer Edition org, as [19 §11](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md#11-local-development) allows; only one hub may be connected to the org at a time (CASM-01).

## 2. AWS demo stack

```mermaid
flowchart LR
    B["Browser"] -->|"HTTPS :443"| CADDY["caddy<br/>/api/v1/* → hub<br/>/console/* → console<br/>/healthz"]
    CADDY -->|"host.docker.internal:8095"| CON["Console on private host gateway"]
    CADDY --> HUB["hub :8080"]
    CON --> HUB
    CON --> ERP["mock-erp :8090<br/>(internal)"]
```

**Built 18 Dec 2026, deployed 18–20 Dec 2026 (deploy runs 1–5), stack destroyed 21 Dec 2026** ([teardown](../evidence/aws-destroy-2026-12-21.md)). The owner chose the console beside the AWS hub, with that hub as the org's only writer, and fault controls only on an isolated local ERP. With `CONSOLE_DEPLOYMENT=demo` the BFF needs an https origin, may write to Salesforce for the approved accounts, edit ERP stock and fulfil orders, and never arms ERP faults (`faults` capability absent).

| Item | Change (CHG-07), as built |
|---|---|
| Image | [`console/Dockerfile`](../../console/Dockerfile): Node 24 LTS (AWS mirror of Docker's official image); the web build runs on the build platform, the runtime holds production dependencies, the BFF source, shared contracts and `web/dist`; runs as `node`; heap capped at 128 MB |
| ECR | Repository `syncbridge-console` (immutable tags, scan on push, last 10 kept) |
| Compose | Service `console` in `compose.yaml` under profile `console`: host network, `mem_limit` 192 MB, CloudWatch group `/syncbridge/demo/console`, `SF_ADDRESS_CODES=true` because the org has state and country picklists and the hub reads their codes (FC-55). It listens only on the Docker bridge gateway (`CONSOLE_LISTEN_HOST`, which the deploy reads from `docker network inspect bridge`), the address Caddy reaches as `host.docker.internal`; 8095 is never published and the security group admits only 80 and 443 |
| Caddy | `handle /console/*` → `host.docker.internal:8095`, `flush_interval -1`, bodies above 16 KB refused; the stream path is excluded from compression; `code` and `state` are deleted from logged query strings. `/internal/console/*` has no route (404) |
| SSM | Hub: `/syncbridge/demo/opsapi/console-public-key-pem`. Console: `/syncbridge/demo/console/{client-id, client-secret, signing-key-pem, presenter-username, instance-url, org-id, account-ids}`; it also reuses `erp/api-key`. All start as the Terraform placeholder; the owner puts the values with the AWS CLI |
| IAM | No change: the instance role already reads `/syncbridge/demo/*`; the deploy role already manages `syncbridge-*` repositories |
| Rollout | `deploy.yml` builds and pushes the third image. On the host, if `console/client-id` is still the placeholder the console stays stopped. Otherwise the host writes `deploy/console/console.env` and `sign.pem` (mode 0600, owner `node`) straight from SSM, so no secret passes through the runner, starts the profile and waits for `/console/healthz` on the gateway, sending the public `Host` because the BFF refuses any other host. The runner's smoke checks then require `/console/healthz` to be 200 (or 502 while unconfigured) and `/internal/console/permit` to be 404. Fingerprints of the console key (hub) and of the Caddyfile (Caddy) make Compose recreate those containers when the key or file changes; run 1 showed that Caddy otherwise keeps its old configuration. Order: deploy 1 creates the parameters (console stopped) → the owner puts the values and adds the AWS callback to `SyncBridge_Console` → deploy 2 starts the console |
| Terraform | ECR repository, log group and SSM parameter names; no new network or IAM resources |
| Still to verify on AWS | Sign-in through the AWS callback, deep links, sustained authenticated SSE through Caddy (CTS-060), memory (CT-6.4) |

**Local rehearsal (18 Dec 2026).** The arm64 image ran in `demo` mode behind the repository's Caddyfile with a local TLS name: page and health 200, session 401 without a cookie, sign-in start 302 with a `Secure` cookie, a 20 KB body 413, `/internal/console/permit` 404, and the callback's `code` and `state` absent from Caddy's log. A wrong `Host` never reached the BFF. Idle memory in local mode was 67 MiB of 192 MiB. No sign-in was done, so nothing was written.

**Memory.** The demo host is a t4g.small (2 GiB). Today: Caddy 128 MB + hub 1,024 MB + mock ERP 512 MB = 1,664 MB of limits, plus the OS and Docker. A 192 MB console brings limits to 1,856 MB. CT-6.4 measures real use; if the host runs short, the options are (a) mock ERP limit to 384 MB after measuring it, or (b) a t4g.medium, about US$0.40 a day more *(estimate)*. The owner decides (COQ-07).

## 3. CI

Job `console` in `ci.yml` (CHG-09), after the hub build so it can use the hub and ERP images:

1. `npm ci` (lockfile), `npm run lint`, `npm run typecheck`, `npx depcruise`.
2. `npm test` (Vitest, web and BFF) with coverage: BFF ≥ 80 % lines, web mappers ≥ 90 % *(proposed)*.
3. `npm run build`; bundle size check; secret scan of `web/dist` (CTS-032).
4. Compose up (hub, ERP, PostgreSQL, ElasticMQ, WireMock, console, Toxiproxy); contract tests; Playwright on three browsers; Lighthouse CI.
5. Docker build of the console image; Trivy (HIGH/CRITICAL fail).

Dependabot gains the `npm` ecosystem for `/console`. `docs-check` is unchanged.

## 4. Monitoring

The console adds no CloudWatch metric (the hub's allow-list of 30 series stays as it is, [ADR-0014](../adr/0014-observability-cloudwatch.md)). It adds:

- Structured JSON logs to the same CloudWatch log group as the other containers, with stream prefix `console`.
- The `/console/healthz` readiness check in the deploy smoke checks.
- Settings shows source age, shared observer budget, last confirmed rolling allowance and BFF health.

The hub's own metrics already show the console's effect: ops-api request counts and 429s by principal, governor lanes, and audit events by issuer.

## 5. Cost

| Item | Estimate |
|---|---|
| Console container on the existing host | 0 extra if memory fits |
| ECR storage for one more image line | < US$0.01 a day |
| CloudWatch logs (≈ 20 MB a day of JSON lines while used) | < US$0.02 a day |
| Instance upgrade if needed (COQ-07) | ≈ US$0.40 a day |

All estimates *(proposed)*; CT-6.4 measures them.

## 6. Release and versioning

Console tasks follow the repository's single version ([18 §10](../18-PROJECT-STRUCTURE-AND-STANDARDS.md#10-versioning-and-releases)). Proposed: each console slice CS1–CS6 is a MINOR release (1.1.0 … 1.6.0), each task a PATCH; the console's version shows on SCR-05 with the commit (COQ-08).

## 7. Teardown

`destroy.yml` removes the console with the rest of `envs/demo`. The External Client App and the Apex class stay in the org; deactivating the External Client App stops console sign-in without a deploy.

## 8. Runbooks

| ID | Situation | Steps |
|---|---|---|
| CRB-01 | Console up but sign-in fails | Check `SF_CLIENT_ID`/secret in SSM match the External Client App; check the callback URL in the app equals `CONSOLE_PUBLIC_URL/auth/callback`; check the user has a `SyncBridge_Monitor_*` permission set; BFF logs `auth.*` with the correlation ID |
| CRB-02 | Hub panel says "stale · 401" | The hub does not trust the console issuer: check the hub's console public key parameter matches the console key; restart the hub after changing it |
| CRB-03 | Hub panel says "rate limited" | Another client uses the observer's principal, or the budget table changed; check the hub's 429 counts by principal; restart the console to reset the schedule |
| CRB-04 | Fault persists | Stop verified owned rule by ID or wait for original expiry. Check independent lab teardown. Quarantine unknown effects for review. Never clear all rules. |
| CRB-05 | Org budget exhausted | Respect governor denial and rolling allowance. Pause demonstrations until verification succeeds. Use approved scrubbed evidence outside a locked session. |
| CRB-06 | Console out of memory | Check the container's restarts and RSS in SCR-05 or `docker stats`; apply the COQ-07 decision |
