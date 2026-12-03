#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUTPUT_DIR="${1:-$ROOT/build/release}"
RELEASE_ID="${GITHUB_SHA:-$(git -C "$ROOT" rev-parse HEAD)}"
STAGING="$(mktemp -d)"
trap 'rm -rf "$STAGING"' EXIT

"$ROOT/gradlew" -p "$ROOT" --no-daemon lab3Bundle copyPostgresDriver

mkdir -p "$STAGING/release/postgresql-module" "$STAGING/release/openapi"
cp "$ROOT/build/libs/organization-service.ear" "$STAGING/release/organization-service.ear"
cp "$ROOT/build/libs/ui.war" "$STAGING/release/ui.war"
cp "$ROOT/spring-orgdirectory-service/build/libs/spring-orgdirectory-service-1.0.0.jar" \
  "$STAGING/release/spring-orgdirectory-service.jar"
cp "$ROOT/wildfly/postgresql-module/module.xml" "$STAGING/release/postgresql-module/module.xml"
cp "$ROOT/wildfly/postgresql-module/postgresql-42.7.5.jar" "$STAGING/release/postgresql-module/postgresql-42.7.5.jar"
cp "$ROOT/openapi/organization-service.yaml" "$ROOT/openapi/orgdirectory-service.yaml" "$STAGING/release/openapi/"
cp "$ROOT/wildfly/setup-wildfly.sh" "$ROOT/wildfly/configure-wildfly.sh" \
  "$ROOT/wildfly/setup-proxy.sh" "$ROOT/wildfly/install-haproxy.sh" \
  "$STAGING/release/"
cp "$ROOT/run-lab3-caller.sh" "$ROOT/run-orgdirectory-migrations.sh" \
  "$ROOT/deploy-second-caller.sh" "$STAGING/release/"
mkdir -p "$STAGING/release/haproxy" "$STAGING/release/swagger"
cp "$ROOT/haproxy/helios.cfg" "$STAGING/release/haproxy/helios.cfg"
cp "$ROOT/swagger/build.sh" "$STAGING/release/swagger/build.sh"
printf '%s\n' "$RELEASE_ID" > "$STAGING/release/release-id"

mkdir -p "$OUTPUT_DIR"
tar -czf "$OUTPUT_DIR/soa-lab3-$RELEASE_ID.tar.gz" -C "$STAGING" release
printf 'Packaged release %s at %s\n' "$RELEASE_ID" "$OUTPUT_DIR/soa-lab3-$RELEASE_ID.tar.gz"
