#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUTPUT_DIR="${1:-$ROOT/build/minio-freebsd-amd64}"

docker build --target freebsd --output "type=local,dest=$OUTPUT_DIR" \
  --file "$ROOT/e2e-tests/helios/Minio.Dockerfile" "$ROOT/e2e-tests/helios"
printf 'FreeBSD amd64 MinIO binary: %s/minio\n' "$OUTPUT_DIR"
