#!/usr/bin/env bash
set -euo pipefail

vm_name=${VM_NAME:-lab2-ubuntu}
snapshot=${VM_SNAPSHOT:-ssh-clean-baseline}

if [[ $(virsh domstate "$vm_name" 2>/dev/null || true) == running ]]; then
  virsh destroy "$vm_name"
fi

virsh snapshot-revert "$vm_name" "$snapshot"
virsh start "$vm_name"
sleep 3
"$(dirname "$0")/ubuntu-ssh.sh" true
