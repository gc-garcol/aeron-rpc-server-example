#!/usr/bin/env bash
# Port-forwards the gateway (UI) and EMQX (WebSocket + dashboard) to this machine. Ctrl+C stops it.
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
require kubectl

pids=()
cleanup() { kill "${pids[@]}" 2>/dev/null || true; }
trap cleanup EXIT INT TERM

kc -n "$NAMESPACE" port-forward "svc/$RELEASE-gateway" "$LOCAL_HTTP_PORT:8080" >/dev/null & pids+=($!)
kc -n "$NAMESPACE" port-forward "svc/$RELEASE-emqx" "$LOCAL_WS_PORT:8083" "$LOCAL_DASHBOARD_PORT:18083" >/dev/null & pids+=($!)
sleep 2
for pid in "${pids[@]}"; do
  kill -0 "$pid" 2>/dev/null || die "port-forward failed: is a local port already in use? (override LOCAL_HTTP_PORT / LOCAL_WS_PORT / LOCAL_DASHBOARD_PORT)"
done

url="http://localhost:$LOCAL_HTTP_PORT/"
[[ "$LOCAL_WS_PORT" != 8083 ]] && url="${url}?broker=ws://localhost:$LOCAL_WS_PORT/mqtt"
log "UI:             $url"
log "EMQX dashboard: http://localhost:$LOCAL_DASHBOARD_PORT (admin / public)"
log "Ctrl+C to stop"
wait
