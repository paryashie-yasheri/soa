#!/usr/bin/env bash
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT="soa-helios-e2e-$$-$RANDOM"
export HELIOS_TEST_UID="$(id -u)" HELIOS_TEST_GID="$(id -g)"
compose=(docker compose --project-name "$PROJECT" --file "$HERE/compose.yaml")
if [[ "${HELIOS_CONSUL_CLUSTER:-0}" == 1 ]]; then
  compose+=(--file "$HERE/consul-cluster.compose.yaml")
fi

cleanup() {
  result=$?
  trap - EXIT
  if ((result != 0)); then
    "${compose[@]}" ps -a >&2 || true
    "${compose[@]}" logs --tail=100 >&2 || true
  fi
  "${compose[@]}" down --volumes --remove-orphans --rmi local || {
    if ((result == 0)); then result=1; fi
  }
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

"${compose[@]}" up -d --build --wait --wait-timeout 240 wildfly minio consul2
"${compose[@]}" up -d --build --wait --wait-timeout 240 gateway caller1 caller2
"${compose[@]}" run --rm --no-deps verify
gateway_logs=$("${compose[@]}" logs --no-color gateway)
for backend in wildfly_application legacy_wildfly_tls; do
  for server in wildfly1 wildfly_fallback; do
    [[ "$gateway_logs" == *" $backend/$server "* ]] || {
      echo "No requests reached $backend/$server" >&2
      exit 1
    }
  done
done

for service in wildfly caller1 caller2 consul consul2 gateway minio; do
  peak=$("${compose[@]}" exec -T "$service" sh -ec '
    for counter in /sys/fs/cgroup/memory.peak /sys/fs/cgroup/memory/memory.max_usage_in_bytes; do
      if [ -r "$counter" ]; then cat "$counter"; exit; fi
    done
    printf unavailable
  ')
  printf '%s peak cgroup memory (bytes): %s\n' "$service" "$peak"
done

test_consul_outage() {
  local agent=$1 failed_port=$2 surviving_port=$3
  "${compose[@]}" stop "$agent"
  # Cold consumers must discover endpoints without an existing cache.
  "${compose[@]}" restart gateway caller1 caller2
  "${compose[@]}" run --rm --no-deps verify python -u /verify.py "$failed_port" "$surviving_port"
  "${compose[@]}" start "$agent"
}

if [[ "${HELIOS_CONSUL_CLUSTER:-0}" == 1 ]]; then
  for agent in consul consul2; do
    if [[ "$agent" == consul ]]; then survivor=61825; else survivor=61818; fi
    "${compose[@]}" stop "$agent"
    "${compose[@]}" run --rm --no-deps verify python -u /verify.py quorum-lost "$survivor"
    "${compose[@]}" start "$agent"
    "${compose[@]}" run --rm --no-deps verify python -u /verify.py quorum-restored
  done
else
  test_consul_outage consul 61818 61825
  test_consul_outage consul2 61825 61818
fi
