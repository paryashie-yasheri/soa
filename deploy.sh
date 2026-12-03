#!/usr/bin/env bash
# Run the local verification suite, build a release, and deploy it to both Helios accounts.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HOST="${HOST:-helios}"
SECOND_HOST="${SECOND_HOST:-helios2}"
STAGING="$(mktemp -d "${TMPDIR:-/tmp}/soa-lab3-deploy.XXXXXX")"
trap 'rm -rf "$STAGING"' EXIT

for command in java bun docker python3 ssh rsync; do
  command -v "$command" >/dev/null 2>&1 || {
    echo "Required command not found: $command" >&2
    exit 1
  }
done

JAVA_MAJOR="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')"
[[ -n "$JAVA_MAJOR" && "$JAVA_MAJOR" -ge 17 ]] || {
  echo "Java 17 or newer is required to build the release" >&2
  exit 1
}
docker info >/dev/null 2>&1 || {
  echo "Docker must be running; the verification suite starts the local Lab 3 stack" >&2
  exit 1
}

echo "==> Checking SSH access to $HOST and $SECOND_HOST"
ssh "$HOST" true
ssh "$SECOND_HOST" true

python3 -m venv "$STAGING/venv"
"$STAGING/venv/bin/python" -m pip install --disable-pip-version-check \
  -r "$ROOT/e2e-tests/requirements.txt"

echo "==> Building and running the full verification suite"
PATH="$STAGING/venv/bin:$PATH" \
  "$ROOT/gradlew" -p "$ROOT" --no-daemon build :e2e-tests:openapiExamples lab3Bundle copyPostgresDriver

ARTIFACT_DIR="$STAGING/release"
mkdir -p "$ARTIFACT_DIR/postgresql-module"
cp "$ROOT/build/libs/organization-service.ear" "$ARTIFACT_DIR/organization-service.ear"
cp "$ROOT/build/libs/ui.war" "$ARTIFACT_DIR/ui.war"
cp "$ROOT/spring-orgdirectory-service/build/libs/spring-orgdirectory-service-1.0.0.jar" \
  "$ARTIFACT_DIR/spring-orgdirectory-service.jar"
cp "$ROOT/wildfly/postgresql-module/module.xml" "$ARTIFACT_DIR/postgresql-module/module.xml"
cp "$ROOT/wildfly/postgresql-module/postgresql-42.7.5.jar" \
  "$ARTIFACT_DIR/postgresql-module/postgresql-42.7.5.jar"

echo "==> Deploying the verified build to both Helios accounts"
HOST="$HOST" SECOND_HOST="$SECOND_HOST" ARTIFACT_DIR="$ARTIFACT_DIR" \
  "$ROOT/deploy-wildfly.sh"
