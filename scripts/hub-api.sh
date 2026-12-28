#!/usr/bin/env bash
# Calls the hub's ops-api (docs/11) on AWS the way the Sync Monitor does: anonymous Apex in the org calls
# SyncMonitorController, whose Named Credential signs a two-minute token for the running user's Monitor role
# (docs/scenario-test-guide.md §2.4). No token or key is handled here; the route table and role checks of the
# controller apply, so a viewer cannot change anything.
#
# Usage:
#   scripts/hub-api.sh GET  /status
#   scripts/hub-api.sh GET  '/sync-records?sfId=001...'
#   scripts/hub-api.sh PUT  /flows/erp-dispatch/state '{"state":"PAUSED","expectedVersion":3}' 'Guide: pause ERP dispatch'
#   scripts/hub-api.sh POST /dlq-messages/<id>/replay '{}' 'Guide: replay after the fault was removed'
#   scripts/hub-api.sh DRY  POST /dlq-messages/<id>/replay '{}'      # dry run (FR-44), writes nothing
# A change needs a reason of 10 to 500 characters; a new Idempotency-Key is made for each call.
# Needs: the Salesforce CLI logged in to the org (alias from SF_TARGET_ORG, default "syncbridge") as a user with a
# SyncBridge Monitor permission set, and python3 to print the JSON.
set -euo pipefail

org=${SF_TARGET_ORG:-syncbridge}
apex_string() { python3 -c 'import json,sys; s=sys.argv[1]; print("\x27" + s.replace("\\", "\\\\").replace("\x27", "\\\x27") + "\x27")' "$1"; }

case "${1:-}" in
  GET)
    call="SyncMonitorController.read($(apex_string "${2:?path}"))" ;;
  DRY)
    call="SyncMonitorController.preview($(apex_string "${2:?method}"), $(apex_string "${3:?path}"), $(apex_string "${4:-{\}}"))" ;;
  POST | PUT)
    call="SyncMonitorController.mutate($(apex_string "$1"), $(apex_string "${2:?path}"), $(apex_string "${3:-{\}}"), $(apex_string "${4:?a reason of 10 to 500 characters}"), UUID.randomUUID().toString())" ;;
  *)
    echo "usage: $0 GET <path> | DRY <method> <path> [body] | POST|PUT <path> <body> <reason>" >&2; exit 2 ;;
esac

out=$(printf 'SyncMonitorController.Result r = %s;\nSystem.debug(LoggingLevel.ERROR, \x27HUB \x27 + r.status + \x27 \x27 + r.body);\n' "$call" |
  sf apex run --target-org "$org" 2>&1) || true
line=$(grep -o 'USER_DEBUG|\[[0-9]*\]|ERROR|HUB .*' <<<"$out" | head -1 | sed 's/^USER_DEBUG|\[[0-9]*\]|ERROR|HUB //' || true)
if [ -z "$line" ]; then
  # The controller reports every refusal (unknown route, role too low, hub 4xx/5xx such as 409 conflict-changed) as
  # an AuraHandledException, which anonymous Apex cannot raise: it surfaces only as a LimitException without the
  # message. Re-read the state (for example the version) or repeat the action in the Sync Monitor app to see why.
  if grep -q 'Can only throw this exception type' <<<"$out"; then
    echo "refused: the controller or the hub rejected the call (wrong path, role or body, or a stale expectedVersion)." >&2
    echo "Anonymous Apex cannot show the reason; re-read the state, or try the same action in the Sync Monitor app." >&2
  else
    grep -E 'Error|Exception|FATAL' <<<"$out" | head -5 >&2
  fi
  exit 1
fi
echo "HTTP ${line%% *}"
python3 -m json.tool <<<"${line#* }" 2>/dev/null || echo "${line#* }"
