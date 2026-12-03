#!/usr/bin/env bash
# Runs on the machine that hosts WildFly (helios). It installs WildFly if needed, reads the
# database credentials from .env (bootstrapped from ~/.pgpass), applies TLS, datasource, EJB,
# and Consul configuration, then starts the Java EE organization application.
#
# Expected layout, created by deploy-wildfly.sh:
#   $DIR/deployments/organization-service.ear, $DIR/deployments/ui.war
#   $DIR/tls/server.p12, $DIR/tls/truststore.p12
#   $DIR/modules/org/postgresql/main/{module.xml,postgresql-*.jar}
#   $DIR/configure-wildfly.sh
set -euo pipefail
umask 077

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
# This private file uses Bash assignment syntax. Never enable shell tracing here.
if [[ -f "$DIR/.env" ]]; then
  set -a
  source "$DIR/.env"
  set +a
fi
WILDFLY_HOME="${WILDFLY_HOME:-$DIR/wildfly}"
WILDFLY_VERSION="${WILDFLY_VERSION:-35.0.1.Final}"
WILDFLY_ZIP="${WILDFLY_ZIP:-}"
SOA_HTTP_PORT="${SOA_HTTP_PORT:-61810}"
SOA_HTTPS_PORT="${SOA_HTTPS_PORT:-61811}"
SOA_HTTPS_REDIRECT_PORT="${SOA_HTTPS_REDIRECT_PORT:-$SOA_HTTPS_PORT}"
SOA_PUBLIC_HOST="${SOA_PUBLIC_HOST:-helios.cs.ifmo.ru}"
SOA_PROXY_PORT="${SOA_PROXY_PORT:-}"
SOA_BIND_ADDRESS="${SOA_BIND_ADDRESS:-0.0.0.0}"
if [[ -n "$SOA_PROXY_PORT" ]]; then
  SOA_BIND_ADDRESS=127.0.0.1
fi
SOA_KEYSTORE_PASSWORD="${SOA_KEYSTORE_PASSWORD:-changeit}"
SOA_TRUSTSTORE_PASSWORD="${SOA_TRUSTSTORE_PASSWORD:-$SOA_KEYSTORE_PASSWORD}"
SOA_EJB_POOL_SIZE="${SOA_EJB_POOL_SIZE:-20}"
SOA_CONSUL_STATIC_CATALOG="${SOA_CONSUL_STATIC_CATALOG:-false}"
SOA_CONSUL_URL="${SOA_CONSUL_URL:-http://127.0.0.1:61818}"
SOA_CONSUL_SERVICE_ADDRESS="${SOA_CONSUL_SERVICE_ADDRESS:-127.0.0.1}"
SOA_CONSUL_SERVICE_PORT="${SOA_CONSUL_SERVICE_PORT:-$SOA_HTTPS_PORT}"
SOA_INTERNAL_API_TOKEN="${SOA_INTERNAL_API_TOKEN:-}"
SCHEMA="${SCHEMA:-s389491}"
PGPASS_FILE="${PGPASS_FILE:-$HOME/.pgpass}"

log() { printf '==> %s\n' "$*"; }

if [[ "$SOA_CONSUL_STATIC_CATALOG" == true ]]; then
  SOA_CONSUL_URL=http://127.0.0.1:61818
  minio_address="$(
    minio_env="${MINIO_ENV_FILE:-$DIR/.minio.env}"
    if [[ -r "$minio_env" ]]; then source "$minio_env"; fi
    printf '%s' "${MINIO_ADDRESS:-127.0.0.1:61823}"
  )"
  if [[ ! "$minio_address" =~ ^([a-zA-Z0-9.-]+):([1-9][0-9]{0,4})$ ]]; then
    echo "Expected MINIO_ADDRESS to contain a hostname or IPv4 address and port" >&2
    exit 1
  fi
  minio_host="${BASH_REMATCH[1]}"
  minio_port="${BASH_REMATCH[2]}"
  if [[ ! "$SOA_CONSUL_SERVICE_ADDRESS" =~ ^[a-zA-Z0-9.-]+$ ||
        ! "$SOA_CONSUL_SERVICE_PORT" =~ ^[1-9][0-9]{0,4}$ ]]; then
    echo "Expected a hostname or IPv4 address and a numeric WildFly service port" >&2
    exit 1
  fi
  sed -e "/id = \"soa-organizations\"/,/^}/ { s/127\\.0\\.0\\.1/$SOA_CONSUL_SERVICE_ADDRESS/g; s/61813/$SOA_CONSUL_SERVICE_PORT/g; }" \
      -e "/id = \"soa-minio\"/,/^}/ { s/127\\.0\\.0\\.1/$minio_host/g; s/61823/$minio_port/g; }" \
      "$DIR/consul/helios-template.hcl" > "$DIR/consul/helios.hcl.tmp"
  mv "$DIR/consul/helios.hcl.tmp" "$DIR/consul/helios.hcl"
fi

# An existing agent takes precedence. For the default loopback endpoint,
# start a private lab agent when the host has the Consul binary installed.
consul_ready() {
  curl -fsS --max-time 3 "${SOA_CONSUL_URL%/}/v1/status/leader" | grep -q ':[0-9]'
}
if ! consul_ready 2>/dev/null; then
  if [[ "${SOA_CONSUL_URL%/}" != http://127.0.0.1:8500 && "${SOA_CONSUL_URL%/}" != http://127.0.0.1:61818 ]]; then
    echo "Configured Consul endpoint is unavailable; check SOA_CONSUL_URL in $DIR/.env" >&2
    exit 1
  fi
  consul_bin="${CONSUL_BIN:-$(command -v consul || true)}"
  consul_bin="${consul_bin:-$HOME/.local/bin/consul}"
  [[ -x "$consul_bin" ]] || { echo "Install consul at $HOME/.local/bin/consul or set SOA_CONSUL_URL in $DIR/.env to a running agent." >&2; exit 1; }
  mkdir -p "$DIR/logs"
  SOA_CONSUL_URL=http://127.0.0.1:61818
  if ! consul_ready 2>/dev/null; then
  log "Starting a loopback Consul agent for Lab 3"
  GOMAXPROCS=2 nohup "$consul_bin" agent -dev -node=soa-lab3 \
    -config-file="$DIR/consul/helios.hcl" -bind=127.0.0.1 -client=127.0.0.1 \
    >"$DIR/logs/consul.log" 2>&1 </dev/null &
  consul_pid=$!
  for _ in $(seq 1 30); do
    consul_ready 2>/dev/null && break
    kill -0 "$consul_pid" 2>/dev/null || break
    sleep 1
  done
  fi
  consul_ready || { echo "Consul failed to become ready; see $DIR/logs/consul.log" >&2; exit 1; }
fi

printf '%s\n' "$SOA_CONSUL_URL" > "$DIR/consul-url"

# --- 1. WildFly itself -------------------------------------------------------------------
if [[ ! -x "$WILDFLY_HOME/bin/standalone.sh" ]]; then
  log "Installing WildFly $WILDFLY_VERSION into $WILDFLY_HOME"
  mkdir -p "$DIR"
  archive="$DIR/wildfly-$WILDFLY_VERSION.zip"
  if [[ -n "$WILDFLY_ZIP" ]]; then
    cp "$WILDFLY_ZIP" "$archive"
  else
    url="https://github.com/wildfly/wildfly/releases/download/$WILDFLY_VERSION/wildfly-$WILDFLY_VERSION.zip"
    log "Downloading $url"
    if command -v curl >/dev/null 2>&1; then curl -fL "$url" -o "$archive"
    elif command -v wget >/dev/null 2>&1; then wget -O "$archive" "$url"
    else echo "Neither curl nor wget is available to download WildFly" >&2; exit 1
    fi
  fi
  if command -v unzip >/dev/null 2>&1; then unzip -q "$archive" -d "$DIR"
  else ( cd "$DIR" && "${JAVA_HOME:-$(dirname "$(dirname "$(command -v java)")")}/bin/jar" xf "$archive" ); fi
  mv "$DIR/wildfly-$WILDFLY_VERSION" "$WILDFLY_HOME"
  rm -f "$archive"
fi

# --- 2. Database credentials from ~/.pgpass ----------------------------------------------
parse_pgpass_line() {
  local line="$1" field="" char escaped=0 i fields=()
  for ((i = 0; i < ${#line}; i++)); do
    char="${line:i:1}"
    if ((escaped)); then
      field+="$char"
      escaped=0
    elif [[ "$char" == '\' ]]; then
      escaped=1
    elif [[ "$char" == ':' ]]; then
      fields+=("$field")
      field=""
    else
      field+="$char"
    fi
  done
  ((escaped == 0)) || return 1
  fields+=("$field")
  [[ ${#fields[@]} -eq 5 ]] || return 1
  PG_HOST="${fields[0]}"
  PG_PORT="${fields[1]}"
  PG_DB="${fields[2]}"
  PG_USER="${fields[3]}"
  PG_PASSWORD="${fields[4]}"
}

if [[ -z "${SOA_DB_USER:-}" || -z "${SOA_DB_PASSWORD:-}" ]]; then
  [[ -f "$PGPASS_FILE" ]] || { echo "No database credentials: $PGPASS_FILE not found" >&2; exit 1; }
  chosen=""
  while IFS= read -r candidate || [[ -n "$candidate" ]]; do
    [[ "$candidate" =~ ^[[:space:]]*(#|$) ]] && continue
    parse_pgpass_line "$candidate" || continue
    [[ -z "${SOA_DB_HOST:-}" || "$PG_HOST" == '*' || "$PG_HOST" == "$SOA_DB_HOST" ]] || continue
    [[ -z "${SOA_DB_PORT:-}" || "$PG_PORT" == '*' || "$PG_PORT" == "$SOA_DB_PORT" ]] || continue
    [[ -z "${SOA_DB_NAME:-}" || "$PG_DB" == '*' || "$PG_DB" == "$SOA_DB_NAME" ]] || continue
    [[ -z "${SOA_DB_USER:-}" || "$PG_USER" == '*' || "$PG_USER" == "$SOA_DB_USER" ]] || continue
    chosen="$candidate"
    break
  done < "$PGPASS_FILE"
  [[ -n "$chosen" ]] || { echo "No matching database credentials in $PGPASS_FILE" >&2; exit 1; }
  parse_pgpass_line "$chosen"
  SOA_DB_USER="${SOA_DB_USER:-$PG_USER}"
  SOA_DB_PASSWORD="${SOA_DB_PASSWORD:-$PG_PASSWORD}"
  PG_HOST="${PG_HOST:-pg}"; [[ "$PG_HOST" == "*" ]] && PG_HOST="pg"
  PG_PORT="${PG_PORT:-5432}"; [[ "$PG_PORT" == "*" ]] && PG_PORT="5432"
  # ~/.pgpass commonly uses a wildcard database; the shared helios database is "studs".
  PG_DB="${SOA_DB_NAME:-$PG_DB}"
  [[ -z "$PG_DB" || "$PG_DB" == "*" ]] && PG_DB="studs"
  log "Using $PG_HOST:$PG_PORT/$PG_DB as user $SOA_DB_USER from $PGPASS_FILE"
fi

PG_HOST="${SOA_DB_HOST:-${PG_HOST:-pg}}"
PG_PORT="${SOA_DB_PORT:-${PG_PORT:-5432}}"
PG_DB="${SOA_DB_NAME:-${PG_DB:-studs}}"
export SOA_DB_USER SOA_DB_PASSWORD
export SOA_JDBC_URL="${SOA_JDBC_URL:-jdbc:postgresql://$PG_HOST:$PG_PORT/$PG_DB?currentSchema=$SCHEMA}"
export SOA_HTTP_PORT SOA_HTTPS_PORT SOA_HTTPS_REDIRECT_PORT SOA_PUBLIC_HOST SOA_KEYSTORE_PASSWORD SOA_TRUSTSTORE_PASSWORD
export SOA_ORGANIZATION_URL="${SOA_ORGANIZATION_URL:-https://localhost:$SOA_HTTPS_PORT}"
export SOA_CONSUL_STATIC_CATALOG
export SOA_EJB_POOL_SIZE SOA_CONSUL_URL SOA_CONSUL_SERVICE_ADDRESS SOA_CONSUL_SERVICE_PORT

if [[ -z "$SOA_INTERNAL_API_TOKEN" ]]; then
  SOA_INTERNAL_API_TOKEN="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
fi
[[ "$SOA_INTERNAL_API_TOKEN" != replace-with-* ]] || {
  echo "Replace the placeholder SOA_INTERNAL_API_TOKEN in $DIR/.env before starting WildFly" >&2
  exit 1
}
export SOA_INTERNAL_API_TOKEN

# Bootstrap once from the existing pgpass; later starts use only this private .env.
if [[ ! -e "$DIR/.env" ]]; then
  (umask 077; for name in SOA_DB_USER SOA_DB_PASSWORD SOA_JDBC_URL SOA_HTTP_PORT SOA_HTTPS_PORT SOA_HTTPS_REDIRECT_PORT SOA_PUBLIC_HOST SOA_KEYSTORE_PASSWORD SOA_TRUSTSTORE_PASSWORD SOA_INTERNAL_API_TOKEN SOA_ORGANIZATION_URL SOA_EJB_POOL_SIZE SOA_CONSUL_URL SOA_CONSUL_SERVICE_ADDRESS SOA_CONSUL_SERVICE_PORT; do
    printf '%s=%q\n' "$name" "${!name}"
  done) > "$DIR/.env"
elif ! grep -Eq '^SOA_INTERNAL_API_TOKEN=[^[:space:]]+' "$DIR/.env"; then
  { sed '/^SOA_INTERNAL_API_TOKEN=/d' "$DIR/.env"; printf 'SOA_INTERNAL_API_TOKEN=%q\n' "$SOA_INTERNAL_API_TOKEN"; } > "$DIR/.env.new"
  mv "$DIR/.env.new" "$DIR/.env"
fi
if ! grep -Eq '^SOA_TRUSTSTORE_PASSWORD=' "$DIR/.env"; then
  { cat "$DIR/.env"; printf 'SOA_TRUSTSTORE_PASSWORD=%q\n' "$SOA_TRUSTSTORE_PASSWORD"; } > "$DIR/.env.new"
  mv "$DIR/.env.new" "$DIR/.env"
fi
chmod 600 "$DIR/.env"

# FreeBSD may reject Java's default memory reservation even for keytool.
keytool() {
  command keytool -J-Xms16m -J-Xmx96m -J-XX:CompressedClassSpaceSize=32m \
    -J-XX:ReservedCodeCacheSize=48m -J-XX:ActiveProcessorCount=2 -J-XX:+UseSerialGC "$@"
}
# Keep the self-signed identity stable across releases; generated keys stay on the server.
mkdir -p "$DIR/tls"
if [[ ! -s "$DIR/tls/server.p12" ]]; then
  keytool -genkeypair -alias soa-lab3 -keyalg RSA -keysize 3072 -storetype PKCS12 \
    -keystore "$DIR/tls/server.p12" -storepass "$SOA_KEYSTORE_PASSWORD" \
    -keypass "$SOA_KEYSTORE_PASSWORD" -validity 825 -dname "CN=$SOA_PUBLIC_HOST, OU=SOA Lab, O=IFMO, C=RU" \
    -ext "SAN=dns:localhost,dns:app,dns:$SOA_PUBLIC_HOST,ip:127.0.0.1"
fi
# Distinguish an unreadable keystore or JVM failure from a missing alias.
keytool -list -keystore "$DIR/tls/server.p12" -storepass "$SOA_KEYSTORE_PASSWORD" >/dev/null
if keytool -list -keystore "$DIR/tls/server.p12" -storepass "$SOA_KEYSTORE_PASSWORD" \
  -alias soa-lab3 >/dev/null 2>&1; then
  SOA_CERT_ALIAS=soa-lab3
elif keytool -list -keystore "$DIR/tls/server.p12" -storepass "$SOA_KEYSTORE_PASSWORD" \
  -alias soa-lab2 >/dev/null 2>&1; then
  # Lab 2 installations already have this stable identity; keep it through the upgrade.
  SOA_CERT_ALIAS=soa-lab2
else
  echo "No soa-lab3/soa-lab2 private-key entry found in $DIR/tls/server.p12" >&2
  exit 1
fi
if [[ ! -s "$DIR/tls/truststore.p12" ]]; then
  keytool -exportcert -rfc -alias "$SOA_CERT_ALIAS" -keystore "$DIR/tls/server.p12" \
    -storepass "$SOA_KEYSTORE_PASSWORD" -file "$DIR/tls/server.crt"
  keytool -importcert -noprompt -alias "$SOA_CERT_ALIAS" -file "$DIR/tls/server.crt" -storetype PKCS12 \
    -keystore "$DIR/tls/truststore.p12" -storepass "$SOA_TRUSTSTORE_PASSWORD"
fi
if [[ ! -s "$DIR/tls/haproxy.pem" ]]; then
  SOA_CERT_PASSWORD="$SOA_KEYSTORE_PASSWORD" openssl pkcs12 -in "$DIR/tls/server.p12" \
    -nodes -passin env:SOA_CERT_PASSWORD -out "$DIR/tls/haproxy.pem"
  chmod 600 "$DIR/tls/haproxy.pem"
fi
chmod 600 "$DIR/tls/server.p12" "$DIR/tls/truststore.p12" "$DIR/tls/haproxy.pem"
export SOA_MANAGEMENT_PORT="${SOA_MANAGEMENT_PORT:-61812}"

# --- 3. Stop any previous instance before touching the configuration ----------------------
# standalone.sh spawns the JVM as a child, so the server is matched by its home directory.
WILDFLY_PATTERN="[j]ava .*jboss.home.dir=$WILDFLY_HOME( |$)"
stop_wildfly() {
  pkill -f "$WILDFLY_PATTERN" 2>/dev/null || true
  for _ in $(seq 1 30); do
    pgrep -f "$WILDFLY_PATTERN" >/dev/null 2>&1 || break
    sleep 1
 done
  if pgrep -f "$WILDFLY_PATTERN" >/dev/null 2>&1; then
    echo "WildFly did not stop within 30 seconds" >&2; exit 1
  fi
  rm -f "$DIR/wildfly.pid"
}
if [[ -f "$DIR/wildfly.pid" ]] || pgrep -f "$WILDFLY_PATTERN" >/dev/null 2>&1; then
  log "Stopping the running WildFly instance"
  stop_wildfly
fi

log "Installing PostgreSQL driver module"
mkdir -p "$WILDFLY_HOME/modules/org/postgresql/main"
cp "$DIR/modules/org/postgresql/main/"* "$WILDFLY_HOME/modules/org/postgresql/main/"

# Preserve the previous scanner deployments outside its scan directory.
mkdir -p "$DIR/lab2-backup"
for legacy in ROOT.war orgdirectory.war; do
  for file in "$WILDFLY_HOME/standalone/deployments/$legacy" "$WILDFLY_HOME/standalone/deployments/$legacy".*; do
    if [[ -f "$file" ]]; then mv "$file" "$DIR/lab2-backup/"; fi
  done
done
log "Deploying the organization EAR"
mkdir -p "$WILDFLY_HOME/standalone/deployments"
cp "$DIR/deployments/organization-service.ear" "$DIR/deployments/ui.war" "$WILDFLY_HOME/standalone/deployments/"

log "Installing TLS material"
install -m 600 "$DIR/tls/server.p12" "$WILDFLY_HOME/standalone/configuration/soa-server.p12"
install -m 600 "$DIR/tls/truststore.p12" "$WILDFLY_HOME/standalone/configuration/soa-truststore.p12"


# --- 5. Server configuration --------------------------------------------------------------
# configure-wildfly.sh is idempotent, so it runs on every deployment to pick up changes to
# the database, port or credentials.
log "Applying WildFly configuration"
SOA_DISABLE_LEGACY_DEPLOYMENTS=true WILDFLY_HOME="$WILDFLY_HOME" "$DIR/configure-wildfly.sh"

# Migrate the old deployment's fixed 1 GiB heap to the runtime options below.
if grep -q 'soa-truststore.p12' "$WILDFLY_HOME/bin/standalone.conf"; then
  sed -i.bak '/soa-truststore.p12/s/-Xms128m -Xmx1g //g' "$WILDFLY_HOME/bin/standalone.conf"
fi
if ! grep -Fq "trustStorePassword=$SOA_TRUSTSTORE_PASSWORD" "$WILDFLY_HOME/bin/standalone.conf"; then
  log "Configuring the server JVM heap and trust store"
  # An explicit -Xmx is required because the default (a quarter of physical RAM) can exceed the
  # per-account memory limit on shared hosts such as helios.
  printf '\nJAVA_OPTS="$JAVA_OPTS %s -Djavax.net.ssl.trustStore=%s/standalone/configuration/soa-truststore.p12 -Djavax.net.ssl.trustStorePassword=%s -Djavax.net.ssl.trustStoreType=PKCS12"\n' \
    "" "$WILDFLY_HOME" "$SOA_TRUSTSTORE_PASSWORD" >> "$WILDFLY_HOME/bin/standalone.conf"
fi

# --- 6. Start -----------------------------------------------------------------------------
mkdir -p "$DIR/logs"
log "Starting WildFly on https://$SOA_BIND_ADDRESS:$SOA_HTTPS_PORT"
JAVA_OPTS="${SOA_SERVER_JAVA_OPTS:--Xms64m -Xmx384m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=64m}" \
  nohup "$WILDFLY_HOME/bin/standalone.sh" -b "$SOA_BIND_ADDRESS" -Djboss.management.http.port="$SOA_MANAGEMENT_PORT" > "$DIR/logs/wildfly.log" 2>&1 < /dev/null &
launcher=$!
jvm=""
for _ in $(seq 1 60); do
  jvm="$(pgrep -f "$WILDFLY_PATTERN" | head -n1 || true)"
  [[ -n "$jvm" ]] && break
  sleep 1
done
echo "${jvm:-$launcher}" > "$DIR/wildfly.pid"

log "Waiting for the deployment to answer"
for _ in $(seq 1 120); do
  if grep -q 'WFLYSRV0025\|WFLYSRV0026' "$DIR/logs/wildfly.log" 2>/dev/null; then break; fi
  sleep 2
done
if grep -q 'WFLYSRV0026' "$DIR/logs/wildfly.log" 2>/dev/null; then
  {
    echo "WildFly started with errors; see $DIR/logs/wildfly.log"
    echo "--- data source diagnostics ---"
    grep -nE 'IJ000453|Caused by|PSQLException|FATAL|Unable to get managed connection' "$DIR/logs/wildfly.log" | tail -20 || true
    echo "--- live connection test ---"
    JAVA_OPTS="${SOA_CLI_JAVA_OPTS:--Xms64m -Xmx512m}" "$WILDFLY_HOME/bin/jboss-cli.sh" --connect --controller="localhost:$SOA_MANAGEMENT_PORT" \
      --command='/subsystem=datasources/data-source=SoaDS:test-connection-in-pool' 2>&1 | tail -20 || true
  } >&2
  exit 1
fi
if ! grep -q 'WFLYSRV0025' "$DIR/logs/wildfly.log"; then
  echo "WildFly startup timed out; see $DIR/logs/wildfly.log" >&2; exit 1
fi
for endpoint in /organizations /openapi/organizations /ui/; do
  curl --fail --silent --show-error --insecure --max-time 30 "https://localhost:$SOA_HTTPS_PORT$endpoint" > /dev/null
done
if [[ -z "$SOA_PROXY_PORT" ]]; then
  curl --fail --silent --show-error --location --insecure --max-redirs 3 --max-time 30 \
    --resolve "$SOA_PUBLIC_HOST:$SOA_HTTPS_REDIRECT_PORT:127.0.0.1" \
    "http://localhost:$SOA_HTTP_PORT/" > /dev/null
fi
log "WildFly is running; APIs and UI passed HTTPS checks (pid $(cat "$DIR/wildfly.pid"))"
