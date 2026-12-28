#!/usr/bin/env bash
# Calls the mock ERP on the AWS Compose host through SSM Run Command (docs/scenario-test-guide.md §2.3). The ERP listens
# only on the host (port 8090; the security group admits 80 and 443 only), so this is the way in. The ERP API key is
# read from Parameter Store on the host and never leaves it: it is not printed, not passed in the command and not
# stored on this machine.
#
# Usage: scripts/erp-admin.sh <METHOD> <PATH> [JSON-BODY]
#   scripts/erp-admin.sh GET /erp/admin/stock
#   scripts/erp-admin.sh POST /erp/admin/orders/SO-000123/fulfilment '{"status":"SHIPPED"}'
# Needs: the AWS CLI logged in to the stack's account (AWS_PROFILE), jq, and permission for ssm:SendCommand.
set -euo pipefail

method=${1:?method: GET, POST, PUT, PATCH or DELETE}
path=${2:?path, e.g. /erp/admin/stock}
body=${3:-}
region=${AWS_REGION:-ap-south-1}

case "$method" in GET | POST | PUT | PATCH | DELETE) ;; *) echo "unknown method: $method" >&2; exit 2 ;; esac
[[ "$path" =~ ^/erp/[A-Za-z0-9_./:?=\&*-]+$ ]] || { echo "unexpected path: $path" >&2; exit 2; }
[ -z "$body" ] || jq -e . >/dev/null <<<"$body" || { echo "the body is not JSON" >&2; exit 2; }

instance=$(aws ec2 describe-instances --region "$region" \
  --filters Name=tag:Name,Values=syncbridge-demo Name=instance-state-name,Values=running \
  --query 'Reservations[0].Instances[0].InstanceId' --output text)
[[ "$instance" == i-* ]] || { echo "no running syncbridge-demo instance" >&2; exit 1; }

encoded=$(printf %s "$body" | base64 | tr -d '\n')
read -r -d '' remote <<EOF || true
set -eu
k=\$(aws ssm get-parameter --region $region --name /syncbridge/demo/erp/api-key --with-decryption --query Parameter.Value --output text)
f=\$(mktemp)
echo '$encoded' | base64 -d > "\$f"
data=""
[ -s "\$f" ] && data="--data-binary @\$f"
curl -sS -X $method -H "X-ERP-Api-Key: \$k" -H 'Content-Type: application/json' -H "X-Correlation-Id: \$(cat /proc/sys/kernel/random/uuid)" \$data -w '\nHTTP %{http_code}\n' 'http://localhost:8090$path'
rm -f "\$f"
EOF

id=$(aws ssm send-command --region "$region" --instance-ids "$instance" --document-name AWS-RunShellScript \
  --comment "erp-admin $method $path" --parameters "$(jq -n --arg s "$remote" '{commands: [$s]}')" \
  --query Command.CommandId --output text)
for _ in $(seq 1 30); do
  status=$(aws ssm get-command-invocation --region "$region" --command-id "$id" --instance-id "$instance" \
    --query Status --output text 2>/dev/null || echo Pending)
  case "$status" in Success | Failed | Cancelled | TimedOut) break ;; esac
  sleep 2
done
aws ssm get-command-invocation --region "$region" --command-id "$id" --instance-id "$instance" \
  --query StandardOutputContent --output text
[ "$status" = Success ] || {
  echo "SSM command $status" >&2
  aws ssm get-command-invocation --region "$region" --command-id "$id" --instance-id "$instance" \
    --query StandardErrorContent --output text >&2
  exit 1
}
