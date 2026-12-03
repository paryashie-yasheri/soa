#!/usr/bin/env bash
# Render and start the unified Lab 3 gateway and optional legacy listener.
set -euo pipefail
umask 077

DIR="${DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
GATEWAY_PORT="${SOA_GATEWAY_PORT:-61815}"
WILDFLY_PORT="${SOA_HTTPS_PORT:-61811}"
LEGACY_PORT="${SOA_PROXY_PORT:-}"
REDIRECT_PORT="${SOA_PROXY_REDIRECT_PORT:-61814}"
HAPROXY_BIN="${HAPROXY_BIN:-haproxy}"
if [[ "$HAPROXY_BIN" == haproxy && -x "$HOME/.local/bin/haproxy" ]]; then
  HAPROXY_BIN="$HOME/.local/bin/haproxy"
fi

ports=("$GATEWAY_PORT" "$WILDFLY_PORT")
if [[ -n "$LEGACY_PORT" ]]; then ports+=("$LEGACY_PORT" "$REDIRECT_PORT"); fi
seen=" "
for port in "${ports[@]}"; do
  if [[ ! "$port" =~ ^[1-9][0-9]{0,4}$ ]] || ((port <= 1024 || port >= 65536)); then
    echo "Invalid HAProxy or WildFly port: $port" >&2
    exit 1
  fi
  if [[ "$seen" == *" $port "* ]]; then
    echo "HAProxy and WildFly ports must be distinct: $port" >&2
    exit 1
  fi
  seen+="$port "
done
command -v "$HAPROXY_BIN" >/dev/null || { echo "HAProxy is required" >&2; exit 1; }

mkdir -p "$DIR/run" "$DIR/logs"
config="$DIR/run/haproxy.cfg"
candidate="$(mktemp "$DIR/run/haproxy.XXXXXX")"
trap 'rm -f -- "$candidate"' EXIT
sed_args=(
  -e "s|@@DIR@@|$DIR|g"
  -e "s|@@GATEWAY_PORT@@|$GATEWAY_PORT|g"
  -e "s|@@WILDFLY_PORT@@|$WILDFLY_PORT|g"
  -e "s|@@LEGACY_PORT@@|$LEGACY_PORT|g"
  -e "s|@@REDIRECT_PORT@@|$REDIRECT_PORT|g"
)
if [[ -z "$LEGACY_PORT" ]]; then
  sed_args+=(-e '/^# BEGIN LEGACY LISTENER$/,/^# END LEGACY LISTENER$/d')
fi
sed "${sed_args[@]}" "$DIR/haproxy/helios.cfg" > "$candidate"
"$HAPROXY_BIN" -c -f "$candidate"
case "${1:-start}" in
  check) exit 0 ;;
  foreground|start) mv -- "$candidate" "$config" ;;
  *) echo "Usage: $0 [start|check|foreground]" >&2; exit 2 ;;
esac
if [[ "${1:-start}" == foreground ]]; then
  exec "$HAPROXY_BIN" -db -f "$config"
fi

# Gracefully replace the previous gateway and, on the first upgrade, the
# standalone legacy proxy. Ignore stale PID files and unrelated processes.
old_pids=()
for pid_file in "$DIR/run/haproxy.pid" "$DIR/haproxy.pid"; do
  [[ -s "$pid_file" ]] || continue
  read -r pid < "$pid_file"
  [[ "$pid" =~ ^[1-9][0-9]*$ ]] || continue
  args="$(ps -ww -p "$pid" -o args= 2>/dev/null || true)"
  if [[ "$args" == *"haproxy "* && ( "$args" == *" -f $config"* || "$args" == *" -f $DIR/haproxy.cfg"* ) ]]; then
    old_pids+=("$pid")
  fi
done
args=(-D -f "$config" -p "$DIR/run/haproxy.pid")
if (("${#old_pids[@]}")); then args+=(-sf "${old_pids[@]}"); fi
"$HAPROXY_BIN" "${args[@]}" >> "$DIR/logs/haproxy.log" 2>&1
rm -f -- "$DIR/haproxy.pid"
echo "HAProxy serves HTTPS on port $GATEWAY_PORT"
