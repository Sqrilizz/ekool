#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PATCH_DIR="$ROOT/patches"
CONFIG="$PATCH_DIR/config.json"
MITMDUMP="${MITMDUMP:-/tmp/opencode/mitm-venv/bin/mitmdump}"
CONFDIR="${MITM_CONFDIR:-/tmp/opencode/mitm-conf}"
PIDFILE="/tmp/opencode/mkool-patches.pid"
WATCHPID="/tmp/opencode/mkool-patches-watch.pid"
MITMLOG="/tmp/opencode/mkool-patches-mitm.log"
PATCHLOG="/tmp/opencode/mkool-patches.log"
WATCHLOG="/tmp/opencode/mkool-patches-watch.log"
ADB="${ADB:-adb}"
CLIENT_URL="http://127.0.0.1:8787"

allow_regex='(ekool\.eu|doubleclick\.net|googlesyndication\.com|googleadservices\.com|admob\.com|applovin\.com|inmobi\.com|unityads\.unity3d\.com|chartboost\.com|vungle\.com|mopub\.com|mediation\.goog|amazon-adsystem\.com|criteo\.com|appnext\.com|fyber\.com|ironsrc\.com|supersonicads\.com|tapjoy\.com)(:[0-9]+)?$'

ensure_client_server() {
  if curl -fsS -m 2 "$CLIENT_URL/api/status" >/dev/null 2>&1; then
    return 0
  fi
  if command -v node >/dev/null 2>&1; then
    (cd "$ROOT/client" && nohup node server.mjs >/tmp/opencode/mkool-lite.log 2>&1 & echo $! >/tmp/opencode/mkool-lite.pid)
    sleep 1
  fi
}

ensure_links() {
  ensure_client_server
  if [ "$($ADB get-state 2>/dev/null || true)" = "device" ]; then
    local reverses
    reverses="$($ADB reverse --list 2>/dev/null || true)"
    if ! echo "$reverses" | grep -q "tcp:8080 tcp:8080"; then
      $ADB reverse tcp:8080 tcp:8080 >/dev/null 2>&1 || true
    fi
    if ! echo "$reverses" | grep -q "tcp:8787 tcp:8787"; then
      $ADB reverse tcp:8787 tcp:8787 >/dev/null 2>&1 || true
    fi
    local proxy
    proxy="$($ADB shell settings get global http_proxy 2>/dev/null | tr -d '\r')"
    if [ "$proxy" != "127.0.0.1:8080" ]; then
      $ADB shell settings put global http_proxy 127.0.0.1:8080 >/dev/null 2>&1 || true
    fi
  fi
}

start_watchdog() {
  if [ -f "$WATCHPID" ] && kill -0 "$(cat "$WATCHPID")" 2>/dev/null; then
    return 0
  fi
  nohup "$0" _watch >"$WATCHLOG" 2>&1 &
  echo $! >"$WATCHPID"
}

stop_watchdog() {
  if [ -f "$WATCHPID" ]; then
    local wpid
    wpid="$(cat "$WATCHPID")"
    if kill -0 "$wpid" 2>/dev/null; then
      kill "$wpid" || true
    fi
    rm -f "$WATCHPID"
  fi
}

start() {
  ensure_client_server
  if [ ! -x "$MITMDUMP" ]; then
    echo "mitmdump not found at $MITMDUMP"
    echo "install: python3 -m venv /tmp/opencode/mitm-venv && /tmp/opencode/mitm-venv/bin/pip install mitmproxy"
    exit 1
  fi
  mkdir -p "$CONFDIR"
  if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "mitmdump already running (pid $(cat "$PIDFILE"))"
  else
    : >"$PATCHLOG"
    nohup "$MITMDUMP" --listen-host 127.0.0.1 -p 8080 \
      --set "confdir=$CONFDIR" \
      --allow-hosts "$allow_regex" \
      -s "$PATCH_DIR/addon.py" >"$MITMLOG" 2>&1 &
    echo $! >"$PIDFILE"
    sleep 1.2
  fi
  ensure_links
  start_watchdog
  if [ "$($ADB get-state 2>/dev/null || true)" = "device" ]; then
    echo "phone: proxy 127.0.0.1:8080 on, reverse 8080/8787 on, watchdog running"
  else
    echo "phone: adb device not connected, proxy not set (watchdog will reconnect)"
  fi
  echo "patches: $(cat "$CONFIG")"
}

stop() {
  stop_watchdog
  if [ "$($ADB get-state 2>/dev/null || true)" = "device" ]; then
    $ADB shell settings put global http_proxy :0 >/dev/null 2>&1 || true
    $ADB reverse --remove tcp:8080 >/dev/null 2>&1 || true
    $ADB reverse --remove tcp:8787 >/dev/null 2>&1 || true
    echo "phone: proxy off, reverse removed"
  fi
  if [ -f "$PIDFILE" ]; then
    PID="$(cat "$PIDFILE")"
    if kill -0 "$PID" 2>/dev/null; then
      kill "$PID" || true
    fi
    rm -f "$PIDFILE"
    echo "mitmdump stopped"
  else
    echo "mitmdump not running"
  fi
}

status() {
  if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "mitmdump: running (pid $(cat "$PIDFILE"))"
  else
    echo "mitmdump: stopped"
  fi
  if [ -f "$WATCHPID" ] && kill -0 "$(cat "$WATCHPID")" 2>/dev/null; then
    echo "watchdog: running (pid $(cat "$WATCHPID"))"
  else
    echo "watchdog: stopped"
  fi
  echo "config: $(cat "$CONFIG")"
  if [ "$($ADB get-state 2>/dev/null || true)" = "device" ]; then
    echo "phone proxy: $($ADB shell settings get global http_proxy | tr -d '\r')"
    echo "phone reverse:"
    $ADB reverse --list 2>/dev/null || true
  fi
  if [ -f "$PATCHLOG" ]; then
    echo "--- patch log (tail) ---"
    tail -12 "$PATCHLOG"
  fi
}

set_value() {
  local key="$1"
  local value="$2"
  node -e '
    const fs = require("fs");
    const file = process.argv[1];
    const key = process.argv[2];
    const raw = process.argv[3];
    let value = raw;
    if (raw === "true") value = true;
    else if (raw === "false") value = false;
    else if (/^-?\d+(\.\d+)?$/.test(raw)) value = Number(raw);
    const config = JSON.parse(fs.readFileSync(file, "utf8"));
    config[key] = value;
    fs.writeFileSync(file, JSON.stringify(config, null, 2) + "\n");
    console.log(`${key} = ${JSON.stringify(value)}`);
  ' "$CONFIG" "$key" "$value"
}

case "${1:-status}" in
  on|start) start ;;
  off|stop) stop ;;
  status) status ;;
  restart) stop; start ;;
  _watch)
    while true; do
      ensure_links
      sleep 2
    done
    ;;
  set)
    if [ $# -lt 3 ]; then echo "usage: $0 set <key> <value>"; exit 1; fi
    set_value "$2" "$3"
    ;;
  list)
    cat "$CONFIG"
    ;;
  *)
    echo "usage: $0 {on|off|status|restart|set <key> <value>|list}"
    exit 1
    ;;
esac
