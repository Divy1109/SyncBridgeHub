# C06 · Console Security

**Status:** Proposed · v0.1.1 · 17 Dec 2026
**Owner role:** Security architect · **Source of truth for:** console sign-in, roles, sessions, hub tokens, allow-lists, browser protections, secrets and the console threat model (CTHR)
**Related:** [ADR-0022](../adr/0022-console-authentication.md) · [ADR-0024](../adr/0024-console-failure-simulation-boundary.md) · [14 hub security](../14-SECURITY-ARCHITECTURE.md) · [ADR-0010](../adr/0010-ops-api-jwt-named-credential.md) · [C05 interfaces](C05-CONSOLE-INTERFACES.md)

**Local implementation.** Pin the Salesforce login issuer, Developer Edition instance, org and presenter username. Verify the signed subject against the Apex identity. Session access tokens remain server-side. The authenticated CLI is used separately for deployment and read-only verification. No CLI session is imported by the console.

## 1. What the console changes in the security picture

| Today | With the console |
|---|---|
| Salesforce data calls share the existing API governor | CHG-10 proposes a restricted permit and feedback path for delegated requests, including role checks |
| The ops-api trusts one issuer: the org, through the Named Credential (ADR-0010) | It also trusts the console's issuer (CHG-01), with the same role rules and expiry |
| ERP admin endpoints are reachable only through SSM on the host | Also through the BFF, for an allow-list of operations, by signed-in operators |
| Caddy publishes `/api/v1/*` and `/healthz` | Also `/console/*` |
| No browser talks to the hub | Browsers talk to the BFF only |

Each of these is a widened surface. The controls below are what keeps it acceptable; the owner approves them through ADR-0022 and ADR-0024 before anything is built.

## 2. Sign-in

1. CAPI-02 starts a one-time, short-lived pre-session with server-held state, nonce, verifier, exact callback and validated return path. Bind it to a temporary HttpOnly SameSite=Lax callback cookie, Secure over HTTPS. Request `openid api` with PKCE S256. See [Salesforce OAuth scopes](https://help.salesforce.com/s/articleView?id=remoteaccess_oauth_tokens_scopes.htm&language=en_US).
2. The user signs in to the org (the org's own policy, MFA included).
3. CAPI-03 consumes the state and pre-session once, exchanges the code and validates the signed ID token using the configured issuer's keys, algorithm allow-list, issuer, audience, expiry, nonce, subject and expected org. Reject untrusted instance URLs. Clear the callback cookie.
4. Use CHG-10 for CHG-06 role lookup. Match user and org to the verified identity, reject missing permission or a denied permit. Rotate to a fresh application session.
5. BFF creates the session: user ID, username, role, org access token (memory only), CSRF token. Cookie as [C05 §1](C05-CONSOLE-INTERFACES.md#1-conventions).

No refresh grant. Revalidate role and token on active sessions every 60 s *(proposed)*, shared across tabs, and before privileged mutations. Never renew idle time on background traffic. At revocation, invalid token, role change or expired verification, invalidate the session and all stream handles, purge caches and stop minting tokens. Close streams within 10 s of detection. A permitted read may outlive revocation by the verification interval. Fail closed if the check cannot run. Always allow local logout.

All Salesforce data requests, including bootstrap and revalidation, require CHG-10 and the console client tag `Sforce-Call-Options: client=SBConsole`. It must not contain `client=SyncBridge`: `EchoPolicy` matches that substring, and `OpportunityChangeHandler` treats a tagged Opportunity change as an echo without comparing values, so a presenter edit carrying it would be ignored. Validate non-integration-user edits against `EchoPolicy` and `OpportunityChangeHandler`. If a genuine edit is suppressed, block that action pending separate review. Do not remove the tag or weaken echo rules.

## 3. Roles and capabilities

The console uses the hub's three roles ([05 §3.3](../05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions)); it adds none.

| Capability | Viewer | Operator | Admin |
|---|:-:|:-:|:-:|
| Access either app, Playground and role-filtered inspection | ✔ | ✔ | ✔ |
| Salesforce and ERP business actions | — | ✔ | ✔ |
| Live failure controls (except SIM-14) and presets | — | ✔ | ✔ |
| SIM-14 quota pressure, DLQ discard, governor share | — | — | ✔ |
| Lab controls (local mode only) | — | ✔ | ✔ |
| Guided scenarios (SCN-12 admin) | — | ✔ | ✔ |
| Stop owned effects and preview eligible lab restoration (share requires admin) | — | ✔ | ✔ |

Authorise role, target, run ownership, isolation and current session on every request. Deny capability violations before upstream actions. Hub enforces its own permissions. The BFF masks viewer values on all sources including errors, cached responses, streams and downloads. Never trust browser-supplied actor, return host, role or record membership.

## 4. Tokens to the hub

| Claim | Value |
|---|---|
| `iss` | `syncbridge-console` |
| `aud` | `syncbridge-ops-api` |
| `sub` | `sb-viewer`, `sb-operator` or `sb-admin`, from the session's role |
| `iat`, `nbf`, `exp` | now, now, now + 120 s |
| Headers sent with it | `X-SB-Actor-Id` (Salesforce user ID), `X-SB-Actor-Name` (username), `X-Correlation-Id`, `Idempotency-Key` |

- Use a dedicated console RS256 key pair per environment. Keep local private keys outside the repo and demo keys in SSM. Pin keys and permitted audiences to exact issuers, including the original LWC issuer. Reject cross-signed tokens and unknown issuers.
- The hub accepts the console issuer only when its public key is configured; removing the parameter and restarting the hub turns the console's access off without touching the LWC.
- The observer's tokens are always `sb-viewer` with actor `console-observer` (masked data, read-only).
- The audit trail records the issuer, so an action taken through the console is distinguishable from one taken through the LWC.

## 5. Sessions, CSRF and browser protections

| Control | Setting |
|---|---|
| Session store | BFF memory; ID 256-bit random; idle 30 min, absolute 8 h *(proposed)* |
| Cookie | `sbc_session`, `HttpOnly`, `Secure` (demo), `SameSite=Strict`, `Path=/console` |
| CSRF | Double check: `X-Console-CSRF` token per session and `Origin` must equal the console origin, on every non-GET |
| Content Security Policy | `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self' <org login host>` |
| Other headers | HSTS (Caddy), `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Cross-Origin-Opener-Policy: same-origin`, `Permissions-Policy` all off |
| Output | React escaping only; no `dangerouslySetInnerHTML`; permitted evidence shown as text |
| Redirects and links | Allow only canonical application routes, safe IDs and filters under `/console/`. Reject off-site, encoded traversal, auth and API paths. Build Lightning URLs from configured org and validated record IDs with opener isolation. |
| Request size | 16 KB bodies (Caddy and BFF) |
| Rate limits | Per session, [C05 §1](C05-CONSOLE-INTERFACES.md#1-conventions); per IP on `/console/auth/*`: 20 a minute |

## 6. Upstream allow-lists

The BFF is not a proxy. Each console endpoint maps to fixed upstream calls ([C05 §4](C05-CONSOLE-INTERFACES.md#4-console-api)); path parameters are validated (Salesforce IDs 15/18 characters of the right key prefix, ERP IDs by pattern, UUIDs, enum values) before an upstream URL is built, and bodies are rebuilt from validated fields rather than forwarded.

| Upstream | Allowed | Never |
|---|---|---|
| Hub | The ops-api calls in [C05 §5](C05-CONSOLE-INTERFACES.md#5-upstream-call-inventory) | `/actuator/**`, management port, API-25 field policies, API-34 audit (not needed in v1), any path not in the table |
| Mock ERP | Exports, ERPAPI-02 and 05 detail, ERPADM-01, 02, 04–10, CHG-03/04 on approved synthetic targets | ERPADM-03, generic proxying, saga-owned write commands |
| Org | Queries on Account, Opportunity, OpportunityLineItem, PricebookEntry with fixed field lists (in demo mode they include `Product2.SB_ERP_Product_Id__c`, readable through the Monitor permission sets, [14](../14-SECURITY-ARCHITECTURE.md)); updates of Account shipping fields and Opportunity stage; composite create of Opportunity + lines; the role endpoint; revoke | Any other object, field, Apex endpoint, Tooling or Metadata API, Bulk API, delete |
| Internal governor | CHG-10 via restricted server identity | Browser, LWC or general ops tokens as permit callers |
| Toxiproxy | Three approved proxies and owned toxics in exclusive local lab | Proxy creation, deletion and external toxics |

Fault parameters are bounded so the console cannot cause harm beyond the demo: probability 0–1, delay ≤ 20 s, count ≤ 50, TTL ≤ 30 min, stock ≥ reserved, governor share 5–50 %.

## 7. Secrets

| Secret | Local | Demo | Rotation |
|---|---|---|---|
| Console issuer private key | developer test key, outside the repository | SSM `/syncbridge/demo/console/issuer-key` (SecureString) | Generate a new pair, put the public half in the hub's parameter, restart both |
| External Client App consumer secret | `.env` | SSM `/syncbridge/demo/console/sf-client-secret` | In the org, then SSM, restart the console |
| Session secret | `.env` | SSM `/syncbridge/demo/console/session-secret` | Change and restart (signs everyone out) |
| ERP API key | `.env` | the existing `/syncbridge/demo/erp/api-key` | As today |

Limit the instance role to required parameter paths in C09. Exclude secrets, authorisation codes, payloads, addresses and raw query strings from logs. Record action ID, actor ID, target ID, environment, decision, reason with sensitive text removed, and verified or unknown outcome.

## 8. Exposure in the demo stack

- Caddy uses the private host gateway described in C09 §2. Keep application, ERP admin and permit ports off public interfaces.
- ERP is reachable only by authorised internal services. The console profile removes direct local ERP publication too.
- Lab controls cannot run in demo: `CONSOLE_LAB=true` with `CONSOLE_MODE=demo` stops the process at start, and the lab adapter's code is never constructed (CTS-033).
- The ZAP baseline runs against `/console/` as it did for the ops-api (CT-6.5).

## 9. Threat model

STRIDE over the console's new surface. Residual risks needing the owner's acceptance are marked **accept?**.

| ID | Threat | STRIDE | Control | Residual |
|---|---|---|---|---|
| CTHR-01 | Stolen session cookie used to act | Spoofing | `HttpOnly`, `Secure`, `SameSite=Strict`, short idle timeout, TLS | Low |
| CTHR-02 | Cross-site request forges an action | Tampering | CSRF token + Origin check; SameSite | Low |
| CTHR-03 | XSS through data from the org or ERP (names, addresses) | Tampering | React escaping, strict CSP, no HTML rendering of upstream data | Low |
| CTHR-04 | Console issuer key stolen; attacker mints admin tokens for the hub | Elevation | Key only in SSM and BFF memory; instance role scoped; hub can drop the issuer by config; audit shows the issuer | Medium: a stolen key reaches admin actions until rotated · **accept?** |
| CTHR-05 | BFF used as an open proxy to internal services | Elevation | Allow-lists per endpoint, validated IDs, rebuilt bodies; no URL from the client | Low |
| CTHR-06 | Abandoned global change | Denial of service | Native expiry or independent disposable lab teardown, exclusive scope, targeted cleanup | Persistent edits need review |
| CTHR-07 | Org exhaustion | Denial of service | Durable CHG-10 cap plus shared governor, feedback, per-session limits | Budget denial can suspend sign-in |
| CTHR-08 | Many open tabs overload the hub | Denial of service | One observer for all browsers within 55 reads/min | Low |
| CTHR-09 | Lab controls enabled on AWS | Elevation | Start-up check; adapter not constructed; test | Low |
| CTHR-10 | Viewer or another tab receives private data | Information disclosure | Server masking, role-aware projections and stream isolation, purge on expiry | Low |
| CTHR-11 | Actions not attributable | Repudiation | Actor headers from the verified Salesforce identity; issuer in audit; BFF action log with correlation ID | Low |
| CTHR-12 | OAuth code interception or replay | Spoofing | PKCE, `state`, `nonce`, exact callback URLs | Low |
| CTHR-13 | Malicious dependency in the npm tree | Tampering | Lockfile, `npm ci`, Dependabot, Trivy on the image, minimal runtime dependencies, distroless base | Medium (npm ecosystem) · **accept?** |
| CTHR-14 | A recorded proof mistaken for live behaviour | Repudiation (of honesty) | "Recorded · not live" label, separate route, never on the live canvas | Low |
| CTHR-15 | The actor headers are asserted by the BFF, not signed into the token (same as ADR-0010's Apex) | Spoofing | The BFF sets them from the verified session only; never from the client | Low, as accepted for the LWC |
| CTHR-16 | A guest (if COQ-01 allows one) triggers faults | Elevation | v1: no guest actions; any guest model is a new decision | — |
