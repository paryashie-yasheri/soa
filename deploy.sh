#!/usr/bin/env bash
# Build and deploy a release to both Helios accounts, then check the live deployment.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HOST="${HOST:-helios}"
REMOTE_DIR="${REMOTE_DIR:-/home/studs/s389491/soa-lab2}"
SECOND_HOST="${SECOND_HOST:-helios2}"
SECOND_DIR="${SECOND_DIR:-/home/studs/s408614/soa-lab3}"
STAGING="$(mktemp -d "${TMPDIR:-/tmp}/soa-lab3-deploy.XXXXXX")"
trap 'rm -rf "$STAGING"' EXIT

for command in java bun python3 ssh rsync; do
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
echo "==> Checking SSH access to $HOST and $SECOND_HOST"
ssh "$HOST" true
ssh "$SECOND_HOST" true

echo "==> Checking private OrgDirectory configuration"
if ! ssh "$HOST" "test -r '$REMOTE_DIR/.orgdirectory.env'"; then
  echo "Missing $HOST:$REMOTE_DIR/.orgdirectory.env; create it from the template with this account's DB credentials and shared S3/Consul settings, then chmod 600" >&2
  exit 1
fi
if ! ssh "$SECOND_HOST" "test -r '$SECOND_DIR/.orgdirectory.env'"; then
  echo "Missing $SECOND_HOST:$SECOND_DIR/.orgdirectory.env; create it from the template with this account's DB credentials and shared S3/Consul settings, then chmod 600" >&2
  exit 1
fi

python3 -m venv "$STAGING/venv"
"$STAGING/venv/bin/python" -m pip install --disable-pip-version-check \
  -r "$ROOT/e2e-tests/requirements.txt"

echo "==> Building release artifacts"
"$ROOT/gradlew" -p "$ROOT" --no-daemon lab3Bundle copyPostgresDriver

ARTIFACT_DIR="$STAGING/release"
mkdir -p "$ARTIFACT_DIR/postgresql-module"
cp "$ROOT/build/libs/organization-service.ear" "$ARTIFACT_DIR/organization-service.ear"
cp "$ROOT/build/libs/ui.war" "$ARTIFACT_DIR/ui.war"
cp "$ROOT/spring-orgdirectory-service/build/libs/spring-orgdirectory-service-1.0.0.jar" \
  "$ARTIFACT_DIR/spring-orgdirectory-service.jar"
cp "$ROOT/wildfly/postgresql-module/module.xml" "$ARTIFACT_DIR/postgresql-module/module.xml"
cp "$ROOT/wildfly/postgresql-module/postgresql-42.7.5.jar" \
  "$ARTIFACT_DIR/postgresql-module/postgresql-42.7.5.jar"

echo "==> Deploying the release to both Helios accounts"
HOST="$HOST" REMOTE_DIR="$REMOTE_DIR" SECOND_HOST="$SECOND_HOST" SECOND_DIR="$SECOND_DIR" ARTIFACT_DIR="$ARTIFACT_DIR" \
  "$ROOT/deploy-wildfly.sh"

verification_status=0
echo "==> Checking the deployed OpenAPI contracts and read-only routes via SSH"
HOST="$HOST" REMOTE_DIR="$REMOTE_DIR" PATH="$STAGING/venv/bin:$PATH" \
  "$ROOT/e2e-tests/scripts/verify-helios-openapi.sh" || verification_status=1

echo "==> Checking Consul health on $HOST"
HOST="$HOST" REMOTE_DIR="$REMOTE_DIR" \
  python3 "$ROOT/scripts/check-helios-consul.py" || verification_status=1
echo "==> Checking Consul health on $SECOND_HOST"
HOST="$SECOND_HOST" REMOTE_DIR="$SECOND_DIR" \
  python3 "$ROOT/scripts/check-helios-consul.py" || verification_status=1
exit "$verification_status"
