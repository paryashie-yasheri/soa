#!/usr/bin/env bash
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HOST="${HOST:-helios}"
REMOTE_DIR="${REMOTE_DIR:-/home/studs/s389491/soa-lab2}"
GATEWAY_PORT="${SOA_GATEWAY_PORT:-61815}"
LOCAL_PORT="${SOA_LIVE_TEST_PORT:-16185}"
WORK_DIR="$(mktemp -d)"
socket="$WORK_DIR/ssh"
cleanup() {
  ssh -S "$socket" -O exit "$HOST" >/dev/null 2>&1 || true
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

# Download only the public leaf certificate over authenticated SSH.
ssh "$HOST" "openssl x509 -in '$REMOTE_DIR/tls/haproxy.pem' -outform PEM" > "$WORK_DIR/server.crt"
ssh -M -S "$socket" -fNT -o ExitOnForwardFailure=yes \
  -L "127.0.0.1:$LOCAL_PORT:127.0.0.1:$GATEWAY_PORT" "$HOST"
python3 "$HERE/openapi_examples.py" --live-port "$LOCAL_PORT" --ca-file "$WORK_DIR/server.crt"
