# Shared settings for scripts/k8s/*.sh. Every value can be overridden from the environment.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CHART="$ROOT/deploy/helm/live-auction"
RELEASE="${RELEASE:-live-auction}"
NAMESPACE="${NAMESPACE:-live-auction}"
KUBE_CONTEXT="${KUBE_CONTEXT:-$(kubectl config current-context)}"
LOCAL_HTTP_PORT="${LOCAL_HTTP_PORT:-8080}"
LOCAL_WS_PORT="${LOCAL_WS_PORT:-8083}"
LOCAL_DASHBOARD_PORT="${LOCAL_DASHBOARD_PORT:-18083}"

kc() { kubectl --context "$KUBE_CONTEXT" "$@"; }
hc() { helm --kube-context "$KUBE_CONTEXT" "$@"; }
log() { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31merror:\033[0m %s\n' "$*" >&2; exit 1; }

require() {
  for tool in "$@"; do
    command -v "$tool" >/dev/null 2>&1 || die "$tool is not installed"
  done
}

# Makes a local docker image available to the cluster nodes.
#  - kind CLI cluster (context kind-<name>): kind load docker-image
#  - Docker Desktop Kubernetes, kind provisioner (nodes are hidden containers): ctr import on each node
#  - Docker Desktop Kubernetes, kubeadm provisioner: the node uses the local docker images already
load_image() {
  local image="$1"
  if [[ "$KUBE_CONTEXT" == kind-* ]]; then
    require kind
    kind load docker-image "$image" --name "${KUBE_CONTEXT#kind-}"
    return
  fi
  local nodes node arch
  nodes="$(kc get nodes -o jsonpath='{.items[*].metadata.name}')"
  for node in $nodes; do
    if docker exec "$node" true >/dev/null 2>&1; then
      # Save only the node's platform: a multi-arch image pulled locally holds just that one.
      arch="$(kc get node "$node" -o jsonpath='{.status.nodeInfo.architecture}')"
      docker save --platform "linux/$arch" "$image" | docker exec -i "$node" ctr -n k8s.io images import - >/dev/null
      echo "    loaded $image into $node"
    elif [[ "$node" == "docker-desktop" ]]; then
      echo "    $node shares the local docker images"
    else
      die "cannot load $image into node $node: push it to a registry the cluster can pull from"
    fi
  done
}
