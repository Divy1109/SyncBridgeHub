# ADR-0009 · Hub-to-Salesforce authentication with the OAuth 2.0 JWT bearer flow

| Field | Value |
|---|---|
| Status | Accepted · 14 Dec 2026 |
| Date / stage | 12 Dec 2026 · design baseline (Slice S0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — |
| Related | FR-01, FR-25, NFR-11 · WF-16 · [14 §2](../14-SECURITY-ARCHITECTURE.md) · ADR-0017 |

## Context
The brief prescribes "OAuth JWT bearer flow with a certificate for server-to-server auth" and a "dedicated integration user with a least-privilege Permission Set", and lets the app be "a Connected App or External Client App, whichever your org currently offers". Since Spring '26, new orgs cannot create new Connected Apps by default; External Client Apps (ECAs) are the replacement and support the same certificate-based JWT bearer flow (verify in the org: [ASM-20](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md#asm-20)). The Pub/Sub API accepts the same OAuth access token, sent as gRPC metadata (`accesstoken`, `instanceurl`, `tenantid`).

## Problem
How does an unattended server authenticate to Salesforce REST, Composite, Bulk API 2.0 and Pub/Sub API without passwords, refresh-token storage or human login?

## Decision
1. Create an **External Client App** `SyncBridge Hub` with OAuth enabled, JWT bearer flow, scopes `api` and `refresh_token, offline_access` (amended 17 Dec 2026, see "Amendment" below), digital certificate = the hub's X.509 public certificate (RSA 2048, 1-year validity), policy "admin-approved users are pre-authorized".
2. Integration user `syncbridge.integration@<org domain>` with the *Salesforce Integration* licence if available in the org (otherwise a standard licence, [22](../22-ASSUMPTIONS-AND-OPEN-QUESTIONS.md)), permission set `SyncBridge_Integration` (object/field permissions listed in [14 §2](../14-SECURITY-ARCHITECTURE.md)) and permission-set access to the ECA.
3. The hub signs a JWT (`iss` = ECA consumer key, `sub` = integration username, `aud` = `https://login.salesforce.com` or the My Domain login URL, `exp` = now + 3 min) with its private key and posts it to `/services/oauth2/token`. The private key (PKCS#8 PEM) and consumer key live in SSM SecureString (ADR-0017).
4. The access token is cached in memory per process and replaced when a call returns `401 INVALID_SESSION_ID` (one re-mint, then fail) or after 60 minutes, whichever is first. Concurrent re-mints are collapsed into one.
5. Certificate rotation: upload the new certificate to the ECA (two certificates may be valid during overlap), switch the SSM parameter, restart; runbook RB-09.

## Amendment · 17 Dec 2026 · `refresh_token` scope (approved by the owner)
The first JWT login on AWS was refused with `invalid_request refresh_token scope is required and the connected app should be installed and preauthorized`, although the app was already pre-authorised for the integration profile. With the scope `refresh_token, offline_access` added to the External Client App, the same assertion was accepted within two minutes and the hub subscribed to its Pub/Sub topics. The JWT bearer flow never returns a refresh token, so the scope gives the hub no long-lived credential: the private key stays the only secret, and the app remains limited to the pre-authorised API-only profile. Not tested: whether a pre-authorised app without the scope works after a longer propagation delay.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Username–password flow | Password and security token stored; blocked by many org policies; no certificate binding |
| Web-server flow with stored refresh token | Requires an interactive first login; refresh token is a long-lived secret |
| Client credentials flow | Viable for ECAs, but uses a client secret rather than a certificate; the brief asks for certificate-based JWT |
| Legacy Connected App | Creation disabled by default in new orgs since Spring '26 |

## Advantages
- No password or refresh token anywhere; the only secret is a private key in SSM.
- Token minting is local and fast; no user interaction ever.
- One identity for every API family, which simplifies auditing in Salesforce ("Last Modified By: SyncBridge Integration").

## Disadvantages
- Certificate expiry is an outage if not tracked (alarm 30 days before).
- ECA setup is manual in Setup (or metadata) and must be documented step by step.

## Consequences
- Every hub write carries `Sforce-Call-Options: client=SyncBridge`, used with the integration user's ID for echo suppression (FR-05).
- Salesforce login history shows one integration user; Setup audit trail covers ECA changes.

## Risks
| Risk | Mitigation |
|---|---|
| Private key leaked | Key only in SSM SecureString (KMS), read by the task role; rotation runbook; Salesforce session revocation |
| Integration user over-privileged | Permission set reviewed in Slice 7 security tests (brief §2.11) |
| ECA policy not pre-authorised → `invalid_grant user hasn't approved this consumer` | Setup checklist in [19](../19-INFRASTRUCTURE-AND-DEPLOYMENT.md); startup health check fails clearly |

## Technical justification
JWT bearer is the only standard Salesforce flow that is fully unattended and certificate-bound, which is what the brief requires and what production integrations use.
