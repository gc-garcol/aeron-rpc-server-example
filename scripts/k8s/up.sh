#!/usr/bin/env bash
# Builds the jars and images, loads them into the local cluster, installs the Helm chart
# (auction-server, auction-gateway and EMQX) and runs `helm test`.
#   SKIP_BUILD=1  reuse the jars already in */target
#   SKIP_TEST=1   do not run helm test
#   EXPOSE=1      make the gateway and EMQX Services LoadBalancer, so Docker Desktop publishes
#                 8080 / 8083 / 18083 on every host interface (LAN, Tailscale) and no port-forward is needed
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
require kubectl helm
require_image_builder

TAG="${IMAGE_TAG:-0.1.0-$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo dev)-$(date +%Y%m%d%H%M%S)}"
log "context $KUBE_CONTEXT, namespace $NAMESPACE, image tag $TAG"

if [[ "${SKIP_BUILD:-0}" != 1 ]]; then
  log "building jars"
  (cd "$ROOT" && ./mvnw -q -DskipTests package)
fi

for module in auction-server auction-gateway; do
  [[ -f "$ROOT/$module/target/$module.jar" ]] || die "$module/target/$module.jar missing: run without SKIP_BUILD"
  log "building image $module:$TAG"
  build_image "$module:$TAG" "$ROOT/$module"
done

# Third-party images already pulled locally are copied in too, so the nodes need not download them.
# Rancher Desktop pulls into the image store the node uses, so there is nothing to copy.
for image in ${PRELOAD_IMAGES:-emqx/emqx:5.10.6 eclipse-mosquitto:2.0.20}; do
  is_rancher_desktop && break
  if docker image inspect "$image" >/dev/null 2>&1; then
    log "preloading $image"
    load_image "$image"
  fi
done

log "fetching chart dependencies (EMQX)"
# dependency build only resolves repositories known to the local Helm config.
helm repo add --force-update emqx https://repos.emqx.io/charts >/dev/null
hc dependency build "$CHART" >/dev/null

expose_args=()
if [[ "${EXPOSE:-0}" == 1 ]]; then
  expose_args=(--set gateway.service.type=LoadBalancer --set emqx.service.type=LoadBalancer)
fi

log "installing release $RELEASE"
hc upgrade --install "$RELEASE" "$CHART" \
  --namespace "$NAMESPACE" --create-namespace \
  --set imageTag="$TAG" \
  ${expose_args[@]+"${expose_args[@]}"} \
  --wait --timeout 5m \
  "$@" >/dev/null

kc -n "$NAMESPACE" get pods -o wide

if [[ "${SKIP_TEST:-0}" != 1 ]]; then
  log "helm test (MQTT -> gateway -> Aeron -> server and back)"
  # The gateway is Ready once HTTP is up; give the Aeron handshake a few tries.
  for attempt in 1 2 3; do
    if hc test "$RELEASE" -n "$NAMESPACE" --logs; then break; fi
    [[ $attempt == 3 ]] && die "helm test failed"
    sleep 5
  done
fi

if [[ "${EXPOSE:-0}" == 1 ]]; then
  log "done. Open http://localhost:8080 (or http://<this machine's LAN/Tailscale IP>:8080); EMQX dashboard on :18083"
else
  log "done. Run scripts/k8s/forward.sh, then open http://localhost:$LOCAL_HTTP_PORT"
fi
