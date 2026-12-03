#!/usr/bin/env bash
set -euo pipefail
umask 077

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
CONFIG_FILE="${ORGDIR_CONFIG_FILE:-$DIR/.orgdirectory.env}"
[[ -r "$CONFIG_FILE" ]] || { echo "Missing private OrgDirectory config: $CONFIG_FILE" >&2; exit 1; }
config_mode="$(stat -c '%a' "$CONFIG_FILE" 2>/dev/null || stat -f '%Lp' "$CONFIG_FILE")"
(( (8#$config_mode & 077) == 0 )) || { echo "$CONFIG_FILE must not be readable by group or others (chmod 600)" >&2; exit 1; }
set -a
source "$CONFIG_FILE"
if [[ -f "$DIR/.env" ]]; then source "$DIR/.env"; fi
set +a
JAR="$DIR/spring-orgdirectory-service.jar"
TRUSTSTORE="$DIR/tls/truststore.p12"
REPLICA_ONLY="${REPLICA_ONLY:-false}"
SECOND_REPLICA_EXTERNAL="${SECOND_REPLICA_EXTERNAL:-true}"
HAPROXY_BIN="${HAPROXY_BIN:-haproxy}"
JAVA_BIN="${JAVA_BIN:-java}"
if [[ -s "$DIR/consul-url" ]]; then read -r SOA_CONSUL_URL < "$DIR/consul-url"; fi
CONSUL_HTTP_ADDR="${CONSUL_HTTP_ADDR:-${SOA_CONSUL_URL:-http://127.0.0.1:61818}}"
ORGANIZATION_SERVICE_URL="${ORGANIZATION_SERVICE_URL:-https://localhost:${SOA_HTTPS_PORT:-61811}}"
CONSUL_SERVICE_ADDRESS="${CONSUL_SERVICE_ADDRESS:-127.0.0.1}"
ORGANIZATION_INTERNAL_TOKEN="${ORGANIZATION_INTERNAL_TOKEN:-${SOA_INTERNAL_API_TOKEN:-}}"
SOA_TRUSTSTORE_PASSWORD="${SOA_TRUSTSTORE_PASSWORD:-${SOA_KEYSTORE_PASSWORD:-changeit}}"

for name in ORGDIR_DB_URL ORGDIR_DB_USER ORGDIR_DB_PASSWORD ORGDIR_S3_ENDPOINT \
  ORGDIR_S3_ACCESS_KEY ORGDIR_S3_SECRET_KEY ORGDIR_S3_BUCKET ORGANIZATION_INTERNAL_TOKEN; do
  [[ -n "${!name:-}" ]] || { echo "Missing $name in $CONFIG_FILE" >&2; exit 1; }
  [[ "${!name}" != replace-with-* ]] || { echo "Replace the placeholder value for $name in $CONFIG_FILE" >&2; exit 1; }
done
[[ "$SOA_TRUSTSTORE_PASSWORD" != replace-with-* ]] || { echo "Replace SOA_TRUSTSTORE_PASSWORD in $CONFIG_FILE" >&2; exit 1; }
if [[ -n "${SOA_INTERNAL_API_TOKEN:-}" && "$ORGANIZATION_INTERNAL_TOKEN" != "$SOA_INTERNAL_API_TOKEN" ]]; then
  echo "ORGANIZATION_INTERNAL_TOKEN must match SOA_INTERNAL_API_TOKEN from $DIR/.env" >&2
  exit 1
fi

command -v "$JAVA_BIN" >/dev/null || { echo "Java is required" >&2; exit 1; }
[[ -f "$JAR" && -f "$TRUSTSTORE" ]] || { echo "Missing caller jar or TLS truststore in $DIR" >&2; exit 1; }
if [[ "$REPLICA_ONLY" != true ]]; then
  DIR="$DIR" HAPROXY_BIN="$HAPROXY_BIN" bash "$DIR/setup-proxy.sh" check
fi

mkdir -p "$DIR/logs" "$DIR/run"
names=(orgdirectory1 orgdirectory2)
if [[ "$REPLICA_ONLY" == true ]]; then names=(orgdirectory2); fi
for name in "${names[@]}"; do
  if [[ -f "$DIR/run/$name.pid" ]]; then
    old_pid="$(cat "$DIR/run/$name.pid")"
    if [[ "$old_pid" =~ ^[1-9][0-9]*$ ]]; then
      old_command="$(ps -ww -p "$old_pid" -o args= 2>/dev/null || true)"
      if [[ "$old_command" == *" -jar $JAR" ]]; then
        kill "$old_pid" 2>/dev/null || true
        for _ in $(seq 1 30); do
          old_command="$(ps -ww -p "$old_pid" -o args= 2>/dev/null || true)"
          [[ "$old_command" == *" -jar $JAR" ]] || break
          sleep 1
        done
        if [[ "$old_command" == *" -jar $JAR" ]]; then
          echo "Previous caller $name did not stop (PID $old_pid)" >&2
          exit 1
        fi
      fi
    fi
    rm -f "$DIR/run/$name.pid"
  fi
done

if [[ "${HELIOS_STATIC_CATALOG:-false}" == true ]]; then
  CONSUL_REGISTRATION_ENABLED=false
  if [[ "$REPLICA_ONLY" == true ]]; then
    CONSUL_HTTP_ADDR=http://127.0.0.1:61825,http://127.0.0.1:61818
  else
    CONSUL_HTTP_ADDR=http://127.0.0.1:61818,http://127.0.0.1:61825
    # The previously deployed applications may deregister on shutdown.
    curl -fsS --max-time 10 -X PUT http://127.0.0.1:61818/v1/agent/reload
  fi
fi

first_port=61816
instances=(1 2)
if [[ "$SECOND_REPLICA_EXTERNAL" == true ]]; then instances=(1); fi
if [[ "$REPLICA_ONLY" == true ]]; then first_port=61816; instances=(2); fi
for instance in "${instances[@]}"; do
  port=$((first_port + instance - 1))
  CONSUL_REGISTRATION_ENABLED="${CONSUL_REGISTRATION_ENABLED:-true}" CONSUL_SERVICE_ID="soa-orgdirectory-$instance" \
    CONSUL_SERVICE_ADDRESS="$CONSUL_SERVICE_ADDRESS" SERVER_ADDRESS=127.0.0.1 SERVER_PORT="$port" CONSUL_HTTP_ADDR="$CONSUL_HTTP_ADDR" \
    SERVER_TOMCAT_ACCESSLOG_ENABLED=true \
    SERVER_TOMCAT_ACCESSLOG_DIRECTORY="$DIR/logs" \
    SERVER_TOMCAT_ACCESSLOG_PREFIX="access-orgdirectory$instance" \
    SERVER_TOMCAT_ACCESSLOG_SUFFIX=.log \
    SERVER_TOMCAT_ACCESSLOG_ROTATABLE=false \
    SERVER_TOMCAT_ACCESSLOG_BUFFERED=false \
    SERVER_TOMCAT_ACCESSLOG_PATTERN='%t %a "%r" %s %b %D' \
    ORGANIZATION_SERVICE_URL="$ORGANIZATION_SERVICE_URL" \
    ORGANIZATION_INTERNAL_TOKEN="$ORGANIZATION_INTERNAL_TOKEN" \
    ORGDIR_S3_CONSUL_SERVICE="${ORGDIR_S3_CONSUL_SERVICE-soa-minio}" \
    nohup "$JAVA_BIN" -Xms32m "-Xmx${SOA_CALLER_MAX_HEAP:-256m}" -XX:CompressedClassSpaceSize=32m -XX:ReservedCodeCacheSize=48m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Djavax.net.ssl.trustStore="$TRUSTSTORE" \
      -Djavax.net.ssl.trustStorePassword="$SOA_TRUSTSTORE_PASSWORD" \
      -Djavax.net.ssl.trustStoreType=PKCS12 -jar "$JAR" \
      >"$DIR/logs/orgdirectory$instance.log" 2>&1 </dev/null &
  echo "$!" > "$DIR/run/orgdirectory$instance.pid"
done

if [[ "$REPLICA_ONLY" == true ]]; then
  replica_port=$((first_port + 1))
  echo "Waiting for the second replica on $replica_port..."
  curl -fsS --max-time 5 --retry 30 --retry-connrefused --retry-delay 1 "http://127.0.0.1:$replica_port/health" >/dev/null
  echo "Second replica is ready on $replica_port"
  exit 0
fi

DIR="$DIR" HAPROXY_BIN="$HAPROXY_BIN" bash "$DIR/setup-proxy.sh"

for port in "$first_port" "$((first_port+1))"; do
  echo "Waiting for replica health on $port..."
  curl -fsS --max-time 5 --retry 30 --retry-connrefused --retry-delay 1 "http://127.0.0.1:$port/health" >/dev/null
done
gateway_port="${SOA_GATEWAY_PORT:-61815}"
curl -fkSs --max-time 5 --retry 30 --retry-connrefused --retry-delay 1 "https://localhost:$gateway_port/_ready" >/dev/null
curl -fkSs --retry 10 --retry-connrefused --retry-delay 1 "https://localhost:$gateway_port/orgdirectory/order/name/false" >/dev/null
if [[ -n "${SOA_PROXY_PORT:-}" ]]; then
  curl -fkSs --max-time 10 "https://localhost:$SOA_PROXY_PORT/organizations" >/dev/null
  location="$(curl -fsS --max-time 10 -o /dev/null -w '%{redirect_url}' "http://localhost:$SOA_PROXY_PORT/ui/?check=1")"
  [[ "$location" == "https://localhost:$gateway_port/ui/?check=1" ]]
fi
echo "HAProxy exposes https://localhost:$gateway_port/orgdirectory/..."
