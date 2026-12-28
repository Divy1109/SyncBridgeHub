#!/usr/bin/env bash
# Mints a local ops-api token (docs/14 §3, profile local-auth) for one role, signed RS256 with the developer's own
# test key. The key is never committed: generate it outside the repository, e.g.
#   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out ~/.syncbridge/test-key.pem
#   openssl pkey -in ~/.syncbridge/test-key.pem -pubout | tr -d '\n'   # → SB_OPSAPI_LOCAL_PUBLIC_KEY_PEM in .env
# Usage: scripts/ops-token.sh <sb-viewer|sb-operator|sb-admin> <private-key.pem> [issuer-org-id] [ttl-seconds]
# The hub accepts the token for at most 5 minutes after it is issued (maxTokenAge), whatever the TTL.
set -euo pipefail

role=${1:?role: sb-viewer, sb-operator or sb-admin}
key=${2:?path to the private key PEM}
issuer=${3:-${SB_OPSAPI_EXPECTED_ISSUER:-00DJ0000000NwTrMAK}}
ttl=${4:-300}

case "$role" in
  sb-viewer | sb-operator | sb-admin) ;;
  *) echo "unknown role: $role" >&2; exit 2 ;;
esac

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

now=$(date +%s)
header=$(printf '{"alg":"RS256","typ":"JWT"}' | b64url)
payload=$(printf '{"iss":"%s","aud":"syncbridge-ops-api","sub":"%s","iat":%d,"nbf":%d,"exp":%d}' \
  "$issuer" "$role" "$now" "$now" "$((now + ttl))" | b64url)
signature=$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -sign "$key" -binary | b64url)
printf '%s.%s.%s\n' "$header" "$payload" "$signature"
