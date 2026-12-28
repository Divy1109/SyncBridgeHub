# ADR-0010 · ops-api authentication: Salesforce-signed JWT through a Named Credential

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-31, FR-36, FR-37 · API-01–API-34 · [05 §3.3](../05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) · [14 §3–§4](../14-SECURITY-ARCHITECTURE.md) |

## Context
The brief says "ops-api behind Spring Security with signed JWT and roles" and "A Salesforce LWC … calls ops-api". An LWC cannot call an external API directly with credentials; Apex callouts through a Named Credential can. External Credentials support a **JWT** authentication protocol in which Salesforce signs a JWT with a certificate stored in the org and sends it as the bearer token; claims `iss`, `sub`, `aud` are configured per principal and `exp` defaults to 2 minutes (exact formula support to verify, [22](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)).

## Problem
How does the ops-api know that a request comes from the SyncBridge Salesforce org, which role the calling user holds, and who the user is — without the hub storing user passwords or calling back into Salesforce?

## Decision
1. Salesforce side: External Credential `SyncBridge_OpsApi_Cred`, protocol **JWT**, signing certificate `SyncBridge_OpsApi_Signing` (self-signed, RSA 2048, created in the org), three **named principals** (amended 17 Dec 2026: `sub` comes from one formula over the custom permissions, not from the principal; see "Amendment" below):

   | Principal | Sequence | `sub` claim (formula result) | Granted by permission set |
   |---|---|---|---|
   | `sb_admin` | 1 | `sb-admin` | `SyncBridge_Monitor_Admin` |
   | `sb_operator` | 2 | `sb-operator` | `SyncBridge_Monitor_Operator` |
   | `sb_viewer` | 3 | `sb-viewer` | `SyncBridge_Monitor_Viewer` |

   Common claims: `sub` = `{!IF($Permission.SyncBridge_Admin, "sb-admin", IF($Permission.SyncBridge_Operator, "sb-operator", IF($Permission.SyncBridge_Viewer, "sb-viewer", "none")))}`, `iss` = the org ID (`00D…`), `aud` = `syncbridge-ops-api`, `exp` = 2 min. A user holding several permission sets uses the principal with the lowest sequence number. Named Credential `SyncBridge_OpsApi` points to `https://<ops domain>/api/v1`.
2. Apex `SyncMonitorController` (`with sharing`) checks the matching custom permission (`SyncBridge_Viewer`/`_Operator`/`_Admin`) before each call and adds `X-SB-Actor-Id` (User ID) and `X-SB-Actor-Name` (username) headers, plus `X-Correlation-Id` and `Idempotency-Key`.
3. Hub side: Spring Security OAuth2 resource server with a custom `JwtDecoder` that validates RS256 against the org's public certificate (PEM in SSM, cached by Caffeine, two keys accepted during rotation), `iss`, `aud`, `exp`, `nbf`, `iat` not older than 5 min, 30 s clock-skew tolerance. `sub` maps to role `SB_ADMIN`/`SB_OPERATOR`/`SB_VIEWER`; anything else is rejected. A route table (method + path → roles) enforces the matrix in [05 §3.3](../05-PRODUCT-REQUIREMENTS.md#3-actors-roles-and-permissions) in the filter chain; `anyRequest().denyAll()` for unmapped paths. *(T-6.2: route table instead of method-level `@PreAuthorize`; the verification keys are read from configuration at start-up, so a certificate change in SSM takes a restart, as docs/19 §5 step 13 already says.)*
4. Audit records the role from the token and the actor from the headers, labelled "asserted by Salesforce" (FR-36).

## Amendment · 17 Dec 2026 · `sub` from the custom permissions (T-6.1)
T-6.1 in the org found that the JWT protocol cannot give each principal its own `sub`. A `JwtBodyClaim` named `sub` in a principal's parameter group is refused ("The ParameterName field must be unique for the following external credential parameter types: JwtBodyClaim"), and a per-principal `AuthParameter` read through `$Credential` is refused too ("The authentication protocol "Jwt" doesn't support … AuthParameter"). Every claim is therefore common to all principals.

The owner chose option A of three: one common `sub` claim whose formula reads the user's custom permissions, highest role first. The alternatives were three External Credentials with one Named Credential each, chosen in Apex (more metadata, same trust), and the Custom-protocol fallback with static per-role keys (long-lived shared secrets, new hub code).

What stays the same: the token is still signed in the org and checked by the hub with the org's certificate; the hub, its role mapping and its tests are unchanged; the permission sets `SyncBridge_Monitor_*` still grant both the custom permission and a principal. What changes: the role in the token comes from the custom permission (layer 2 of [14 §4](../14-SECURITY-ARCHITECTURE.md#4-authorisation-and-the-lwc)), and the principal now only decides whether the user may call at all. "Highest first" gives the same result as the old "lowest sequence wins" rule. A user with a principal but no custom permission gets `sub` = `none`, which the hub refuses. Verified in the org on 17 Dec 2026 ([evidence](../evidence/S6-sync-monitor-org-20261217.md)): the metadata deploys, the console's 9 Apex tests pass, a real call to `GET /api/v1/status` answers 200, and the admin-only discard route lets an Admin through (404 for an unknown message) but answers 403 to the same user holding only the Viewer set, so the formula is evaluated at callout time.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Hub-issued API key in a Named Credential (Custom protocol header) | Static shared secret; no per-role separation unless three keys; rotation is manual |
| OAuth 2.0 JWT bearer flow to a hub token endpoint | Hub must run an authorization server; more moving parts for the same trust |
| Per-user principal with username in `sub` | Hub would need its own user→role mapping, duplicating Salesforce permission sets; formula support unverified |
| mTLS between Salesforce and the hub | Salesforce supports client certificates on callouts, but ALB/Caddy mTLS setup and certificate management outweigh the benefit for a demo |

## Advantages
- No secret stored in the hub except a public certificate.
- Roles are granted in one place (Salesforce permission sets), and checked twice (Apex and hub).
- Tokens live 2 minutes; a stolen token is short-lived.

## Disadvantages
- The actor identity is asserted by Apex, not signed into the token (named principals share a `sub`).
- No `jti`, so the hub cannot detect a replayed token within its 2-minute life; TLS and short expiry are the controls.
- Requires a public HTTPS endpoint with a trusted certificate (Caddy with Let's Encrypt or ALB + ACM) and a domain name ([22](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)).

## Consequences
- Local development uses a test signing key and a profile `local-auth` that accepts tokens signed by it; never enabled in AWS (startup check).
- k6 and ZAP tests mint tokens with the test key (Slice 7).

## Risks
| Risk | Mitigation |
|---|---|
| JWT protocol claim configuration differs from the documentation | Happened: no per-principal `sub` (T-6.1, 17 Dec 2026); `sub` is a formula over the custom permissions (Amendment). Checked by real calls as Admin and as Viewer; fallback if a later release stops evaluating it: three External Credentials, one per role |
| Signing certificate rotated in Salesforce without updating the hub | Hub accepts two certificates; runbook RB-10; 401 alarm |
| Overly broad ops-api exposure | Only `/api/v1/**` and health exposed; rate limit per principal (60 requests/min); ZAP baseline |

## Technical justification
This uses only platform features on both sides (Named/External Credentials and a standard resource server), keeps the role source of truth in Salesforce, and satisfies the brief's "signed JWT and roles" with no extra servers.
