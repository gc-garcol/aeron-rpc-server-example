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

# Rancher Desktop (containerd engine): nerdctl builds straight into the namespace the kubelet reads.
is_rancher_desktop() { [[ "$KUBE_CONTEXT" == rancher-desktop ]]; }

# Checks that the tool which builds images for this cluster is usable.
require_image_builder() {
  if is_rancher_desktop; then
    local runtime
    runtime="$(kc get nodes -o jsonpath='{.items[0].status.nodeInfo.containerRuntimeVersion}')"
    [[ "$runtime" == containerd://* ]] \
      || die "Rancher Desktop runs $runtime: select the containerd engine (Preferences > Container Engine)"
    require nerdctl
  else
    require docker
  fi
}

# Builds an image and makes it available to the cluster nodes.
build_image() {
  local image="$1" dir="$2"
  if is_rancher_desktop; then
    nerdctl --namespace k8s.io build -q -t "$image" "$dir" >/dev/null
  else
    docker build -q -t "$image" "$dir" >/dev/null
    load_image "$image"
  fi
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
