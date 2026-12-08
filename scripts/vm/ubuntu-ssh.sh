#!/usr/bin/env bash
set -euo pipefail

vm_name=${VM_NAME:-lab2-ubuntu}
ssh_port=${VM_SSH_PORT:-2222}

if [[ $(virsh domstate "$vm_name" 2>/dev/null || true) != running ]]; then
  virsh start "$vm_name"
  for _ in {1..30}; do
    [[ $(virsh domstate "$vm_name" 2>/dev/null || true) == running ]] && break
    sleep 1
  done
fi

virsh qemu-monitor-command "$vm_name" --hmp "hostfwd_add hostnet0 tcp::${ssh_port}-:22" 2>/dev/null || true
exec ssh -p "$ssh_port" -o StrictHostKeyChecking=accept-new "${VM_SSH_USER:-vboxuser}@127.0.0.1" "$@"
