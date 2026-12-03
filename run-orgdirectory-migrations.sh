#!/usr/bin/env bash
set -euo pipefail
umask 077

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
CONFIG_FILE="${ORGDIR_CONFIG_FILE:-$DIR/.orgdirectory.env}"
JAR="${JAR:-$DIR/spring-orgdirectory-service.jar}"

[[ -r "$CONFIG_FILE" ]] || { echo "Missing private OrgDirectory config: $CONFIG_FILE" >&2; exit 1; }
[[ -s "$JAR" ]] || { echo "Missing OrgDirectory application jar: $JAR" >&2; exit 1; }
config_mode="$(stat -c '%a' "$CONFIG_FILE" 2>/dev/null || stat -f '%Lp' "$CONFIG_FILE")"
(( (8#$config_mode & 077) == 0 )) || { echo "$CONFIG_FILE must not be readable by group or others (chmod 600)" >&2; exit 1; }
set -a
source "$CONFIG_FILE"
set +a

for name in ORGDIR_DB_URL ORGDIR_DB_USER ORGDIR_DB_PASSWORD; do
  [[ -n "${!name:-}" ]] || { echo "Missing $name in $CONFIG_FILE" >&2; exit 1; }
  [[ "${!name}" != replace-with-* ]] || { echo "Replace the placeholder value for $name in $CONFIG_FILE" >&2; exit 1; }
done

# Helios exposes host memory to Java even when the account cannot reserve it.
"${JAVA_BIN:-java}" -Xms32m "-Xmx${SOA_CALLER_MAX_HEAP:-256m}" \
  -XX:CompressedClassSpaceSize=32m -XX:ReservedCodeCacheSize=48m \
  -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -jar "$JAR" \
  --spring.main.web-application-type=none \
  --spring.main.banner-mode=off \
  --reports.worker.enabled=false \
  --reports.s3.enabled=false \
  --consul.registration.enabled=false
