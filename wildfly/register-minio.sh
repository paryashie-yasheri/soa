#!/usr/bin/env bash
set -euo pipefail

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
env_file="${MINIO_ENV_FILE:-$DIR/.minio.env}"
if [[ -r "$env_file" ]]; then source "$env_file"; fi
if [[ -s "$DIR/consul-url" ]]; then read -r SOA_CONSUL_URL < "$DIR/consul-url"; fi
consul="${SOA_CONSUL_URL:-http://127.0.0.1:61818}"
address="${MINIO_ADDRESS:-127.0.0.1:61823}"
# The advertised address must be reachable by both callers.
if [[ ! "$address" =~ ^([a-zA-Z0-9.-]+):([1-9][0-9]{0,4})$ ]]; then
  echo "Expected MINIO_ADDRESS to contain a hostname or IPv4 address and port" >&2
  exit 1
fi
host="${BASH_REMATCH[1]}"
port="${BASH_REMATCH[2]}"
health="http://$address/minio/health/live"
curl -fsS --max-time 3 "$health" >/dev/null
curl -fsS --max-time 5 -X PUT -H 'Content-Type: application/json' \
  --data-binary @- "${consul%/}/v1/agent/service/register?replace-existing-checks=true" <<JSON
{"ID":"soa-minio","Name":"soa-minio","Address":"$host","Port":$port,"Check":{"HTTP":"$health","Interval":"5s","Timeout":"2s"}}
JSON
