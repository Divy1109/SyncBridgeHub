# ADR-0022 · Console authentication: Salesforce sign-in for people, a console-signed token issuer for the hub

| Field | Value |
|---|---|
| Status | Accepted for the local integration only · 17 Dec 2026 · AWS changes excluded |
| Date / stage | 17 Dec 2026 · console design baseline (CS0) |
| Deciders | Project owner |
| Supersedes / superseded by | — / — (extends [ADR-0010](0010-ops-api-jwt-named-credential.md); does not change it) |
| Related | [C06](../console/C06-CONSOLE-SECURITY.md) · CFR-01–03 · CHG-01, CHG-05, CHG-06 · COQ-01, COQ-03 · [14](../14-SECURITY-ARCHITECTURE.md) · [11 §2.3](../11-API-SPECIFICATION.md#23-authentication-and-authorisation) |

## Context
The ops-api accepts a bearer JWT signed by the org through the Named Credential, `sub` mapped to viewer, operator or admin, actor headers set by Apex, 2-minute expiry (ADR-0010); locally, a `local-auth` test key. The console's server (ADR-0021) must call the ops-api for live data and recovery actions, and must also act in the org as a real user (create an Opportunity, mark it Closed Won), so that the hub receives genuine Salesforce events. Roles are already granted in the org through the `SyncBridge_Monitor_*` permission sets and their custom permissions.

## Problem
How does a person prove who they are and what role they hold, and how does the console's server prove that to the hub, without a new user store and without routing live polling through Salesforce?

## Decision
1. Salesforce web server flow with PKCE S256, one-use state, nonce and `openid api`. Verify ID token signature, expected org, issuer, subject, audience and expiry per C06 §2. Register exact callback URLs.
2. **The role comes from the org.** A small Apex REST resource (CHG-06) returns the signed-in user's role from the custom permissions `SyncBridge_Admin` / `_Operator` / `_Viewer`, highest first, exactly as ADR-0010's `sub` formula does. No SyncBridge permission → no session.
3. Keep org tokens in server memory only. No refresh grant. Revalidate on active sessions every 60 s *(proposed)* and before privileged writes. Revocation, role change or lapsed validation ends API access and stream replay. Shared authorisation is an availability dependency.
4. **The hub trusts a second issuer** (CHG-01): `iss` `syncbridge-console`, `aud` `syncbridge-ops-api`, RS256 with a console-only key pair, `sub` from the session's role, 2-minute expiry, the same claim checks as today. The hub accepts it only when the console's public key is configured. Actor headers carry the verified Salesforce user ID and username. Audit records the issuer.
5. **The observer** uses the same issuer with `sub` `sb-viewer` and actor `console-observer`: read-only, masked.
6. Bind each issuer to its own key and audience, including local tests. Deny cross-issuer keys.
7. Require CHG-10 for every delegated org data request including role lookup. A private permit and feedback path in the Salesforce module applies ADR-0011 plus durable rolling console charges. Send `Sforce-Call-Options: client=SyncBridge`. Keep bearer tokens in the BFF. No fallback to an independent counter. This adds a trust boundary and storage requiring COQ-13 and G-security before implementation.

## Alternatives considered
| Option | Why not chosen |
|---|---|
| Route every console call through Apex and the existing Named Credential | No hub change, but every live poll becomes an org API call: at one read a second that is ≈ 86,000 calls a day against a ≈ 15,000 allocation; adds 270–460 ms per call (NT-04) |
| Shared static API key for the console | Long-lived shared secret, no role separation, no user identity |
| Console-local user accounts | A new user store, passwords to manage, roles duplicated from the org |
| Let the BFF hold an admin token for everyone | Every action would run with the highest role; actors not attributable |
| Hub as an OAuth authorization server | A new security component in the integration engine for one client |

## Advantages
- No new user store; one place grants roles (permission sets), checked three times (Apex role endpoint, BFF, hub).
- Hub observation consumes no org calls. Active session checks and delegated operations consume org allowance.
- Actions in the org are taken by the real user, so the hub sees genuine events and the org's audit shows who did what.
- The LWC path (ADR-0010) is unchanged.

## Disadvantages
- A second trusted issuer on the ops-api: a stolen console key could mint admin tokens until rotated (CTHR-04).
- Actor identity is asserted by the BFF, not signed into the token, the same limitation ADR-0010 accepted for Apex.
- An Apex class and an External Client App to deploy and maintain in the org.

## Consequences
- Hub issuer and governor changes need configuration, tests and docs per C05 §6. Verify genuine user edits survive echo suppression before enabling them.
- Org: CHG-05 and CHG-06 deployed by the owner (gate G-org).
- SSM: console issuer key, client secret, session secret.

## Risks
| Risk | Mitigation |
|---|---|
| Console key compromise | Key only in SSM and process memory; instance role scoped; issuer disabled by removing its public key; audit shows the issuer; rotation in C06 §7 |
| OAuth misconfiguration (open redirect, code replay) | PKCE, `state`, `nonce`, exact callback URLs, same-origin `returnTo` only (CTS-001) |
| Developer Edition licences limit sign-ins | v1 is presenter-only (COQ-01) |

## Technical justification
The proposed trust path keeps role assignment with Salesforce and routine observation on the Hub. The BFF becomes a trusted issuer and delegated caller. Approve its keys, private permit scope and audit controls before enabling either capability.
