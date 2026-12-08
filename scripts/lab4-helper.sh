#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
mode=${1:-e2e}

case "$mode" in
  e2e)
    cd "$root"
    ./gradlew lab3StackReset :e2e-tests:test
    ;;
  install-vm)
    vm=${VM_NAME:-lab4-ubuntu-server}
    snapshot=${VM_SNAPSHOT:-ssh-clean-baseline}
    port=${SSH_PORT:-2223}
    target=${SSH_TARGET:-vboxuser@127.0.0.1}
    virsh_uri=${VIRSH_URI:-qemu:///system}
    virsh -c "$virsh_uri" snapshot-revert "$vm" "$snapshot" --running
    virsh -c "$virsh_uri" qemu-monitor-command "$vm" --hmp "hostfwd_add hostnet0 tcp::${port}-:22" 2>/dev/null || true
    for _ in {1..60}; do
      if timeout 1 bash -c "</dev/tcp/127.0.0.1/$port" 2>/dev/null; then
        break
      fi
      sleep 2
    done
    timeout 2 bash -c "</dev/tcp/127.0.0.1/$port" 2>/dev/null || { echo "SSH did not come up on port $port" >&2; exit 1; }
    SSH_PORT="$port" "$root/scripts/install-soap-callee-ubuntu.sh" "$target"
    ;;
  *)
    echo "Usage: $0 [e2e|install-vm]" >&2
    exit 2
    ;;
esac
