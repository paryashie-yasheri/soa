#!/usr/bin/env bash
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT="soa-helios-e2e-$$-$RANDOM"
export HELIOS_TEST_UID="$(id -u)" HELIOS_TEST_GID="$(id -g)"
compose=(docker compose --project-name "$PROJECT" --file "$HERE/compose.yaml")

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

"${compose[@]}" up -d --build --wait --wait-timeout 240 gateway caller1 caller2
"${compose[@]}" run --rm --no-deps verify

for service in wildfly caller1 caller2 consul gateway minio; do
  peak=$("${compose[@]}" exec -T "$service" sh -ec '
    for counter in /sys/fs/cgroup/memory.peak /sys/fs/cgroup/memory/memory.max_usage_in_bytes; do
      if [ -r "$counter" ]; then cat "$counter"; exit; fi
    done
    printf unavailable
  ')
  printf '%s peak cgroup memory (bytes): %s\n' "$service" "$peak"
done
