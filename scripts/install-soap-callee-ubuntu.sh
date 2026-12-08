#!/usr/bin/env bash
set -euo pipefail

# Usage: scripts/install-soap-callee-ubuntu.sh user@ubuntu-host [remote-project-dir]
# First SSH session installs OS packages with sudo; type the account's sudo password
# when prompted. Build output, certificates, and Compose data are generated remotely.

target=${1:?Usage: $0 user@ubuntu-host [remote-project-dir]}
remote_dir=${2:-soa-lab4-soap-callee}
ssh_port=${SSH_PORT:-22}
project_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)

ssh_opts=(-p "$ssh_port" -o BatchMode=no -o StrictHostKeyChecking=accept-new)

echo "Installing CLI build tools and Docker Engine on $target (sudo password may be requested)."
ssh -tt "${ssh_opts[@]}" "$target" 'sudo -v && sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y ca-certificates curl gnupg git openjdk-21-jdk unzip xz-utils && sudo install -m 0755 -d /etc/apt/keyrings && curl -fsSL https://download.docker.com/linux/ubuntu/gpg | sudo gpg --dearmor --yes -o /etc/apt/keyrings/docker.gpg && sudo chmod a+r /etc/apt/keyrings/docker.gpg && . /etc/os-release && echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/ubuntu $VERSION_CODENAME stable" | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null && sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin && sudo systemctl enable --now docker && sudo usermod -aG docker "$(id -un)"'

echo "Installing Bun for the SSH account."
ssh "${ssh_opts[@]}" "$target" 'curl -fsSL https://bun.sh/install | bash'

echo "Transferring the current worktree to $target:$remote_dir."
ssh "${ssh_opts[@]}" "$target" "mkdir -p '$remote_dir'"
tar --exclude-vcs --exclude=.gradle --exclude=build --exclude=node_modules --exclude=target --exclude=.idea --exclude=output --exclude=tls -czf - -C "$project_root" . \
  | ssh "${ssh_opts[@]}" "$target" "tar -xzf - -C '$remote_dir'"

echo "Building and starting the SOAP-callee stack."
if ! ssh -tt "${ssh_opts[@]}" "$target" "cd '$remote_dir' && PATH=\"\$HOME/.bun/bin:\$PATH\" ./gradlew lab3StackUp"; then
  echo "Initial stack start failed; retrying once after the build cache has warmed."
  ssh -tt "${ssh_opts[@]}" "$target" "cd '$remote_dir' && PATH=\"\$HOME/.bun/bin:\$PATH\" ./gradlew lab3StackUp"
fi

echo "Waiting for the Mule REST facade and caller integration."
ssh "${ssh_opts[@]}" "$target" "for attempt in \$(seq 1 60); do if curl --insecure --silent --fail 'https://localhost:62812/organizations?page=1&size=10' >/dev/null && curl --insecure --silent --fail https://localhost:62812/orgdirectory/order/name/false >/dev/null; then exit 0; fi; sleep 5; done; echo 'Mule-backed Organization REST facade did not become ready' >&2; exit 1"
echo "SOAP-callee variant is installed. Gateway: https://$target:62812/ui/"
