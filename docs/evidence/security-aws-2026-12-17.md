# Security scan NT-07 (ZAP baseline) on AWS · 17 Dec 2026

**Date:** 17 Dec 2026, 07:32–07:37 UTC.

**Target:** the demo stack at `https://<name>.duckdns.org` (Caddy in front of the hub, ap-south-1), hub `4163088`.

**Tool:** OWASP ZAP 2.17.0 (`ghcr.io/zaproxy/zaproxy:2.17.0`), run from a laptop with Docker.

**Scope and what differs from the local run** ([security-2026-12-16](security-2026-12-16.md)):
- **Unauthenticated only.** The AWS hub accepts only tokens signed by the org's External Credential, and its key was not used here. So ZAP saw what anyone on the internet sees.
- **Authenticated ops-api responses:** the local run scanned them with a test token (0 FAIL, two accepted warnings). That result stands.

## How it was run

```bash
docker run --rm -v "$PWD/zap":/zap/wrk:rw ghcr.io/zaproxy/zaproxy:2.17.0 \
  zap-baseline.py -t <url> -m 1 -I -J <name>.json -r <name>.html
```

Targets: `/`, `/api/v1/status` and `/healthz`. The spider ran for 1 minute. The reports stayed in the scratch directory; they hold no token.

## Results

| Target | URLs | FAIL | WARN | PASS |
|---|---|---|---|---|
| `/` | 4 | 0 | 1 × 10049 on `robots.txt` (404) | 67 |
| `/api/v1/status` | 7 | 0 | 1 × 10049 on `/`, `/api`, `robots.txt`, `sitemap.xml` (404s) and `/api/v1/status` (401) | 67 |
| `/healthz` | 5 | 0 | 1 × 10049 on `robots.txt` (404) | 67 |

**No HIGH, CRITICAL or FAIL finding.** The one warning, 10049 "Storable/Non-Storable Content", is informational. Every instance is a 404 or a 401 that carries no data, and the local run already accepted it.

**Spot checks with `curl` and `openssl`:**
- **Response without a token:** `GET /api/v1/status` answers `401` with `WWW-Authenticate: Bearer`, `Cache-Control: no-store` and `Strict-Transport-Security: max-age=31536000`. It also sends `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY` and `Cross-Origin-Resource-Policy: same-origin` (added after finding 3 of the local run).
- **TLS:** TLS 1.3 (`TLS_AES_128_GCM_SHA256`), with a Let's Encrypt certificate (issuer `YE2`, valid until 16 Mar 2027).
- **Proxy log:** the access log redacts the `Authorization` header (628 of 628 entries checked during NT-04, [load-aws-2026-12-17](load-aws-2026-12-17.md)).

## Not covered

- An active scan (ZAP full scan) against the live demo.
- An authenticated scan on AWS (see Scope).
- OWASP Dependency-Check, which needs the NVD API key (B-2); Trivy covered the dependencies locally.
