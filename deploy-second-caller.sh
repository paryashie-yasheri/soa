#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HOST="${HOST:-helios}"
REMOTE_DIR="${REMOTE_DIR:-/home/studs/s389491/soa-lab2}"
SECOND_HOST="${SECOND_HOST:-helios2}"
SECOND_DIR="${SECOND_DIR:-/home/studs/s408614/soa-lab3}"
ARTIFACT_DIR="${ARTIFACT_DIR:-}"
SPRING_JAR="${ARTIFACT_DIR:+$ARTIFACT_DIR/spring-orgdirectory-service.jar}"
SPRING_JAR="${SPRING_JAR:-$ROOT/spring-orgdirectory-service/build/libs/spring-orgdirectory-service-1.0.0.jar}"
TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TEMP_DIR"' EXIT

[[ -s "$SPRING_JAR" ]] || { echo "Missing Spring Boot artifact: $SPRING_JAR" >&2; exit 1; }
ssh "$SECOND_HOST" "test -r '$SECOND_DIR/.orgdirectory.env' && umask 077 && mkdir -p '$SECOND_DIR/tls' '$SECOND_DIR/logs' '$SECOND_DIR/run' '$SECOND_DIR/consul'"
ssh "$SECOND_HOST" 'test -x "$HOME/.local/bin/consul"' || {
  echo "Provision Consul on $SECOND_HOST with ./send-consul.sh $SECOND_HOST before deploying." >&2
  exit 1
}
scp "$HOST:$REMOTE_DIR/consul/helios.hcl" "$TEMP_DIR/helios.hcl"
rsync -t --checksum -- "$TEMP_DIR/helios.hcl" "$ROOT/consul/helios-secondary.hcl" "$ROOT/consul/start-secondary.sh" "$SECOND_HOST:$SECOND_DIR/consul/"
ssh "$SECOND_HOST" "bash '$SECOND_DIR/consul/start-secondary.sh'"
rsync --progress -t --checksum -- "$ROOT/wildfly/.orgdirectory.env.example" "$SECOND_HOST:$SECOND_DIR/.orgdirectory.env.example"
ssh "$HOST" "test -s '$REMOTE_DIR/tls/truststore.p12'"
scp "$HOST:$REMOTE_DIR/tls/truststore.p12" "$TEMP_DIR/truststore.p12"

rsync --progress -t --checksum -- "$SPRING_JAR" "$SECOND_HOST:$SECOND_DIR/spring-orgdirectory-service.jar"
rsync --progress -pt --chmod=F600 -- "$TEMP_DIR/truststore.p12" "$SECOND_HOST:$SECOND_DIR/tls/truststore.p12"
rsync --progress -t -- "$ROOT/run-lab3-caller.sh" "$SECOND_HOST:$SECOND_DIR/run-lab3-caller.sh"
rsync --progress -t -- "$ROOT/run-orgdirectory-migrations.sh" "$SECOND_HOST:$SECOND_DIR/run-orgdirectory-migrations.sh"
ssh "$SECOND_HOST" "chmod +x '$SECOND_DIR/run-lab3-caller.sh' '$SECOND_DIR/run-orgdirectory-migrations.sh' && cd '$SECOND_DIR' && bash run-orgdirectory-migrations.sh && HELIOS_STATIC_CATALOG=true REPLICA_ONLY=true DIR='$SECOND_DIR' bash run-lab3-caller.sh"
