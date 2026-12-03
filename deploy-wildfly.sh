#!/usr/bin/env bash
# Builds the WildFly deployment and installs it on helios:
#   * the Java EE organization EAR and Spring Boot directory caller
#   * WildFly itself (downloaded on the host if missing) with an HTTP-to-HTTPS redirect
#   * a PostgreSQL data source configured by soa-lab2/.env
#   * the React client at /ui/ and API documentation at /ui/docs/ as ui.war
#
# Run it from the repository root; it uses ssh/rsync to reach the host.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HOST="${HOST:-helios}"
REMOTE_DIR="${REMOTE_DIR:-/home/studs/s389491/soa-lab2}"
SECOND_HOST="${SECOND_HOST:-helios2}"
SECOND_DIR="${SECOND_DIR:-/home/studs/s408614/soa-lab3}"
ARTIFACT_DIR="${ARTIFACT_DIR:-}"
export HOST REMOTE_DIR SECOND_HOST SECOND_DIR
WILDFLY_VERSION="${WILDFLY_VERSION:-35.0.1.Final}"
WILDFLY_HOME="${WILDFLY_HOME:-}"
SOA_HTTPS_PORT="${SOA_HTTPS_PORT:-61813}"
SOA_HTTP_PORT="${SOA_HTTP_PORT:-61810}"
SOA_HTTPS_REDIRECT_PORT="${SOA_HTTPS_REDIRECT_PORT:-$SOA_HTTPS_PORT}"
SCHEMA="${SCHEMA:-s389491}"
PUBLIC_HOST="${PUBLIC_HOST:-helios.cs.ifmo.ru}"
SOA_PUBLIC_HOST="${SOA_PUBLIC_HOST:-$PUBLIC_HOST}"
if [[ -z "$ARTIFACT_DIR" ]]; then
  command -v bun >/dev/null 2>&1 || { echo 'Bun is required to build the frontend; install it before deploying' >&2; exit 1; }
  JAVA_MAJOR="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')"
  [[ -n "$JAVA_MAJOR" && "$JAVA_MAJOR" -ge 17 ]] || { echo 'Java 17 or newer is required to build the WARs' >&2; exit 1; }
  echo "==> Building the Lab 3 release bundle"
  "$ROOT/gradlew" -p "$ROOT" --no-daemon lab3Bundle copyPostgresDriver
  ARTIFACT_DIR="$ROOT/build/release-stage"
  mkdir -p "$ARTIFACT_DIR/postgresql-module"
  cp "$ROOT/build/libs/organization-service.ear" "$ARTIFACT_DIR/organization-service.ear"
  cp "$ROOT/build/libs/ui.war" "$ARTIFACT_DIR/ui.war"
  cp "$ROOT/spring-orgdirectory-service/build/libs/spring-orgdirectory-service-1.0.0.jar" "$ARTIFACT_DIR/spring-orgdirectory-service.jar"
  cp "$ROOT/wildfly/postgresql-module/module.xml" "$ARTIFACT_DIR/postgresql-module/module.xml"
  cp "$ROOT/wildfly/postgresql-module/postgresql-42.7.5.jar" "$ARTIFACT_DIR/postgresql-module/postgresql-42.7.5.jar"
fi
command -v rsync >/dev/null || { echo "rsync is required for deployment" >&2; exit 1; }
EAR="$ARTIFACT_DIR/organization-service.ear"
SPRING_JAR="$ARTIFACT_DIR/spring-orgdirectory-service.jar"
UI_WAR="$ARTIFACT_DIR/ui.war"
POSTGRES_DRIVER_JAR="$ARTIFACT_DIR/postgresql-module/postgresql-42.7.5.jar"
for artifact in "$EAR" "$SPRING_JAR" "$UI_WAR" "$POSTGRES_DRIVER_JAR" "$ARTIFACT_DIR/postgresql-module/module.xml"; do
  [[ -s "$artifact" ]] || { echo "Missing or empty release artifact: $artifact" >&2; exit 1; }
done

echo "==> Checking MinIO provisioning on $HOST"
ssh "$HOST" "test -x \$HOME/.local/soa-lab3/bin/minio && test -r '$REMOTE_DIR/.minio.env'" || {
  echo "Provision the user-local MinIO binary and $REMOTE_DIR/.minio.env before deploying. See doc/deploy.md." >&2
  exit 1
}

echo "==> Checking Consul provisioning on $SECOND_HOST"
ssh "$SECOND_HOST" 'test -x "$HOME/.local/bin/consul"' || {
  echo "Provision Consul on $SECOND_HOST with ./send-consul.sh $SECOND_HOST before deploying." >&2
  exit 1
}

echo "==> Preparing $HOST:$REMOTE_DIR"
ssh "$HOST" "command -v rsync >/dev/null && umask 077 && mkdir -p '$REMOTE_DIR/deployments' '$REMOTE_DIR/tls' '$REMOTE_DIR/logs' '$REMOTE_DIR/modules/org/postgresql/main' '$REMOTE_DIR/swagger' '$REMOTE_DIR/openapi' '$REMOTE_DIR/haproxy' '$REMOTE_DIR/consul'"

echo "==> Uploading the deployment bundle"
rsync --progress -t --checksum -- "$EAR" "$HOST:$REMOTE_DIR/deployments/organization-service.ear"
rsync --progress -t --checksum -- "$SPRING_JAR" "$HOST:$REMOTE_DIR/spring-orgdirectory-service.jar"
rsync --progress -t --checksum -- "$UI_WAR" "$HOST:$REMOTE_DIR/deployments/ui.war"
rsync --progress -t --checksum -- "$ARTIFACT_DIR/postgresql-module/module.xml" "$POSTGRES_DRIVER_JAR" "$HOST:$REMOTE_DIR/modules/org/postgresql/main/"
rsync --progress -t --checksum -- "$ROOT/wildfly/configure-wildfly.sh" "$ROOT/wildfly/setup-wildfly.sh" "$ROOT/wildfly/setup-proxy.sh" "$ROOT/wildfly/install-haproxy.sh" "$ROOT/wildfly/.env.example" "$ROOT/wildfly/.orgdirectory.env.example" "$ROOT/wildfly/start-minio.sh" "$HOST:$REMOTE_DIR/"

rsync --progress -t --checksum -- "$ROOT/swagger/build.sh" "$HOST:$REMOTE_DIR/swagger/"
rsync --progress -t --checksum -- "$ROOT/consul/helios.hcl" "$HOST:$REMOTE_DIR/consul/helios-template.hcl"
rsync --progress -t --checksum -- "$ROOT/haproxy/helios.cfg" "$HOST:$REMOTE_DIR/haproxy/helios.cfg"
rsync --progress -t --checksum -- "$ROOT/run-lab3-caller.sh" "$HOST:$REMOTE_DIR/run-lab3-caller.sh"
rsync --progress -t --checksum -- "$ROOT/run-orgdirectory-migrations.sh" "$HOST:$REMOTE_DIR/run-orgdirectory-migrations.sh"
rsync --progress -t --checksum -- "$ROOT/openapi/organization-service.yaml" "$ROOT/openapi/orgdirectory-service.yaml" "$HOST:$REMOTE_DIR/openapi/"

echo "==> Starting the user-local S3 service"
ssh "$HOST" "DIR='$REMOTE_DIR' bash '$REMOTE_DIR/start-minio.sh'"

echo "==> Applying OrgDirectory migrations in the primary account schema"
ssh "$HOST" "cd '$REMOTE_DIR' && bash run-orgdirectory-migrations.sh"

echo "==> Installing user-local HAProxy if it is missing"
ssh "$HOST" "cd '$REMOTE_DIR' && if [ ! -x \$HOME/.local/bin/haproxy ]; then bash install-haproxy.sh; else echo 'Reusing user-local HAProxy'; fi"

echo "==> Installing and starting WildFly on $HOST"
ssh "$HOST" "chmod +x '$REMOTE_DIR/configure-wildfly.sh' '$REMOTE_DIR/setup-wildfly.sh' '$REMOTE_DIR/run-lab3-caller.sh' '$REMOTE_DIR/run-orgdirectory-migrations.sh' && SOA_CONSUL_STATIC_CATALOG=true DIR='$REMOTE_DIR' WILDFLY_HOME='$WILDFLY_HOME' WILDFLY_VERSION='$WILDFLY_VERSION' SOA_HTTP_PORT='$SOA_HTTP_PORT' SOA_HTTPS_PORT='$SOA_HTTPS_PORT' SOA_HTTPS_REDIRECT_PORT='$SOA_HTTPS_REDIRECT_PORT' SOA_PUBLIC_HOST='$SOA_PUBLIC_HOST' SCHEMA='$SCHEMA' '$REMOTE_DIR/setup-wildfly.sh'"

echo "==> Deploying the second caller to $SECOND_HOST"
"$ROOT/deploy-second-caller.sh"
echo "==> Starting the primary caller and unified HAProxy gateway"
ssh "$HOST" "cd '$REMOTE_DIR' && HELIOS_STATIC_CATALOG=true SOA_HTTPS_PORT='$SOA_HTTPS_PORT' bash run-lab3-caller.sh"

echo "Lab 3 gateway: https://$PUBLIC_HOST:61815/ui/"
