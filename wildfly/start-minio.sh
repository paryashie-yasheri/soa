#!/usr/bin/env bash
set -euo pipefail
umask 077

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
ENV_FILE="${MINIO_ENV_FILE:-$DIR/.minio.env}"
[[ -r "$ENV_FILE" ]] || { echo "Missing private MinIO credentials: $ENV_FILE" >&2; exit 1; }
set -a
source "$ENV_FILE"
set +a
BIN="${MINIO_BIN:-$HOME/.local/soa-lab3/bin/minio}"
DATA_DIR="${MINIO_DATA_DIR:-$HOME/.local/share/soa-lab3/minio}"
ADDRESS="${MINIO_ADDRESS:-127.0.0.1:61823}"
CONSOLE_ADDRESS="${MINIO_CONSOLE_ADDRESS:-127.0.0.1:61824}"
PID_FILE="$DIR/run/minio.pid"
LOG_FILE="$DIR/logs/minio.log"

[[ -x "$BIN" ]] || { echo "Missing user-local MinIO binary: $BIN" >&2; exit 1; }
if curl -fsS --max-time 2 "http://$ADDRESS/minio/health/live" >/dev/null 2>&1; then
  echo "MinIO is already ready at http://$ADDRESS"
  exit 0
fi

[[ -n "${MINIO_ROOT_USER:-}" && -n "${MINIO_ROOT_PASSWORD:-}" ]] || {
  echo "MINIO_ROOT_USER and MINIO_ROOT_PASSWORD are required in $ENV_FILE" >&2
  exit 1
}

mkdir -p "$DATA_DIR" "$DIR/run" "$DIR/logs"
GOMAXPROCS=2 MINIO_ROOT_USER="$MINIO_ROOT_USER" MINIO_ROOT_PASSWORD="$MINIO_ROOT_PASSWORD" \
  nohup "$BIN" server "$DATA_DIR" --address "$ADDRESS" --console-address "$CONSOLE_ADDRESS" \
    >>"$LOG_FILE" 2>&1 </dev/null &
pid=$!
printf '%s\n' "$pid" > "$PID_FILE"

for _ in $(seq 1 30); do
  if curl -fsS --max-time 2 "http://$ADDRESS/minio/health/live" >/dev/null 2>&1; then
    echo "MinIO is ready at http://$ADDRESS"
    exit 0
  fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 1
done

kill "$pid" 2>/dev/null || true
echo "MinIO failed to start; recent log follows:" >&2
tail -n 30 "$LOG_FILE" >&2
exit 1
