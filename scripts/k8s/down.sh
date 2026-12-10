#!/usr/bin/env bash
# Uninstalls the release and deletes its namespace.
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
require kubectl helm

if hc status "$RELEASE" -n "$NAMESPACE" >/dev/null 2>&1; then
  log "uninstalling $RELEASE"
  hc uninstall "$RELEASE" -n "$NAMESPACE" --wait >/dev/null
fi
log "deleting namespace $NAMESPACE"
kc delete namespace "$NAMESPACE" --ignore-not-found --wait=true >/dev/null
log "done"
