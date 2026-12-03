#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
consul_bin="${CONSUL_BIN:-$HOME/.local/bin/consul}"
endpoint=http://127.0.0.1:61825
agent_name() {
  "$consul_bin" members -http-addr="$endpoint" 2>/dev/null | awk 'NR == 2 {print $1}'
}

if [[ "$(agent_name)" != soa-lab3-secondary ]]; then
  GOMAXPROCS=2 nohup "$consul_bin" agent -dev -node=soa-lab3-secondary \
    -bind=127.0.0.1 -client=127.0.0.1 -config-file="$DIR/helios.hcl" \
    -config-file="$DIR/helios-secondary.hcl" >"$DIR/../logs/consul.log" 2>&1 </dev/null &
  pid=$!
  for _ in $(seq 1 30); do
    [[ "$(agent_name)" == soa-lab3-secondary ]] && break
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
  done
fi
[[ "$(agent_name)" == soa-lab3-secondary ]] || { echo "Secondary Consul failed to start. See logs/consul.log." >&2; exit 1; }
"$consul_bin" reload -http-addr="$endpoint"
printf '%s\n' "$endpoint" > "$DIR/../consul-url"
