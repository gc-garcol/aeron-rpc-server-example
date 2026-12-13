# Running on Kubernetes (Docker Desktop / kind / Rancher Desktop)

The Helm chart in `deploy/helm/live-auction` installs the whole system into one namespace:

| Workload | Kind | Service | Ports |
|---|---|---|---|
| `live-auction-server` | Deployment, 1 replica | ClusterIP | UDP 2000 (Aeron requests) |
| `live-auction-gateway` | Deployment, 1 replica | ClusterIP | TCP 8080 (FE), UDP 2001 on the pod IP (Aeron replies) |
| `live-auction-emqx` | StatefulSet from the [official EMQX chart](https://github.com/emqx/emqx/tree/master/deploy/charts/emqx) | ClusterIP | 1883 MQTT, 8083 WebSocket, 18083 dashboard |

```
Browser --port-forward 8083--> live-auction-emqx <--1883-- live-auction-gateway --UDP 2000--> live-auction-server
Browser --port-forward 8080--> live-auction-gateway <--UDP 2001 (pod IP)-------------------- live-auction-server
```

## Requirements

- Docker Desktop with Kubernetes enabled (Settings → Kubernetes). Both the **kind** provisioner (nodes `desktop-control-plane`, `desktop-worker`) and the **kubeadm** provisioner (node `docker-desktop`) work. A cluster made with the `kind` CLI works too (context `kind-<name>`).
- Or Rancher Desktop with Kubernetes enabled and the **containerd** engine (context `rancher-desktop`). Images are built with its `nerdctl`, so Docker is not needed.
- `kubectl`, `helm` 3.8+ (tested with 4.0), JDK 25 (to build the jars).
- Internet access the first time, for the EMQX chart and images that are not already pulled.

## Quick start

```bash
./scripts/k8s/up.sh        # build jars + images, load them into the nodes, helm install, helm test
./scripts/k8s/forward.sh   # port-forward 8080 (UI), 8083 (MQTT over WS), 18083 (dashboard); Ctrl+C stops
open http://localhost:8080 # open it in two windows and bid
./scripts/k8s/down.sh      # uninstall and delete the namespace
```

The FE connects to `ws://<page host>:8083/mqtt`, so both forwards have to run. The local ports must be free: stop `docker compose` EMQX and any gateway jar running locally first, or choose other ports:

```bash
LOCAL_HTTP_PORT=9080 LOCAL_WS_PORT=9083 LOCAL_DASHBOARD_PORT=19083 ./scripts/k8s/forward.sh
# prints http://localhost:9080/?broker=ws://localhost:9083/mqtt
```

### Without port-forward (LAN / Tailscale)

`kubectl port-forward` only listens on `127.0.0.1`, so other machines cannot reach it. Install with `EXPOSE=1` instead:

```bash
EXPOSE=1 ./scripts/k8s/up.sh   # same as --set gateway.service.type=LoadBalancer --set emqx.service.type=LoadBalancer
```

Docker Desktop (both provisioners) publishes LoadBalancer Services on every host interface, so `http://localhost:8080` and `http://<LAN or Tailscale IP>:8080` both work, with EMQX on 8083 (WS) and 18083 (dashboard). The FE picks the broker from the page host, so no `?broker=` is needed. Stop `forward.sh` first, because it holds the same ports. This also publishes EMQX 1883/8883/8084 and the dashboard (default `admin` / `public`) to anyone who can reach the machine. To go back to port-forward, run `up.sh` again without `EXPOSE`.

## What `up.sh` does

1. `./mvnw -DskipTests package` builds `auction-server.jar` and `auction-gateway.jar` (`SKIP_BUILD=1` skips this).
2. `docker build` makes the images `auction-server:<tag>` and `auction-gateway:<tag>` from each module's `Dockerfile` (`eclipse-temurin:25-jre`, non-root uid 10001, Aeron JVM flags in `JDK_JAVA_OPTIONS`). The tag is `0.1.0-<git sha>-<timestamp>`, so every run rolls out new pods. Set `IMAGE_TAG` to pin one.
3. It loads the images into the cluster, because the nodes do not see the local Docker images:
   - Docker Desktop, kind provisioner: `docker save | docker exec -i <node> ctr -n k8s.io images import -` on every node (the node containers are hidden from `docker ps` but accept `docker exec`).
   - `kind` CLI cluster: `kind load docker-image`.
   - Docker Desktop, kubeadm provisioner: nothing to do.
   - Rancher Desktop: nothing to do. Step 2 uses `nerdctl --namespace k8s.io build`, which writes straight into the image store the node uses.

   `emqx/emqx:5.10.6` and `eclipse-mosquitto:2.0.20` are copied the same way when they are already pulled locally (`PRELOAD_IMAGES` overrides the list); otherwise the nodes pull them.
4. `helm dependency build`, then `helm upgrade --install live-auction ... --namespace live-auction --create-namespace --wait`. Any extra arguments are passed to Helm, e.g. `./scripts/k8s/up.sh --set server.antiSnipingMs=5000`.
5. `helm test live-auction`: a mosquitto pod publishes `GET_SNAPSHOT` to `auction/cmd/<id>` and expects a `SNAPSHOT` on `auction/reply/<id>`. A `SNAPSHOT` only comes back when MQTT → gateway → Aeron → server → gateway → MQTT all work; when the Aeron link is down the gateway answers `ERROR SERVER_UNAVAILABLE` instead (`SKIP_TEST=1` skips this step).

Script settings (environment variables): `RELEASE` (default `live-auction`), `NAMESPACE` (`live-auction`), `KUBE_CONTEXT` (current context), `IMAGE_TAG`, `SKIP_BUILD`, `SKIP_TEST`, `EXPOSE`, `PRELOAD_IMAGES`, `LOCAL_HTTP_PORT`, `LOCAL_WS_PORT`, `LOCAL_DASHBOARD_PORT`.

## Using Helm directly

```bash
helm repo add emqx https://repos.emqx.io/charts   # once; dependency build needs the repo
helm dependency build deploy/helm/live-auction
helm upgrade --install live-auction deploy/helm/live-auction -n live-auction --create-namespace \
  --set imageTag=<tag already loaded into the nodes>
helm test live-auction -n live-auction --logs
```

Main values (`values.yaml` has the full list):

| Value | Default | Meaning |
|---|---|---|
| `imageTag` | chart `appVersion` | Tag of both app images |
| `server.lots` | built-in sample lots | `AUCTION_LOTS`: `id\|name\|startingPrice\|minIncrement\|durationSeconds;...` |
| `server.antiSnipingMs` | `10000` | Anti-sniping window |
| `server.port` / `gateway.aeronPort` | `2000` / `2001` | Aeron UDP ports |
| `aeron.streamId` | `1001` | Aeron stream id |
| `aeron.channelParams` | `term-length=1m` | Appended to the gateway's channels (see below) |
| `gateway.mqtt.url` | `tcp://<release>-emqx:1883` | Use an external broker (then set `emqx.enabled=false`) |
| `gateway.requestTimeoutMs` | `2000` | Time before a request answers `TIMEOUT` |
| `gateway.service.type` | `ClusterIP` | E.g. `LoadBalancer` on a cluster that has one |
| `emqx.*` | 1 replica, image `5.10.6` | Passed to the EMQX chart |

## How Aeron is wired in the cluster

- The server subscribes on `aeron:udp?endpoint=0.0.0.0:2000`. The gateway publishes to the server's **ClusterIP Service** (`live-auction-server:2000`), so the address stays the same when the server pod is replaced.
- The gateway's return channel is `aeron:udp?endpoint=$(POD_IP):2001`, with the pod IP from the downward API. The gateway sends this channel in its `ConnectRequest` and the server publishes replies straight to that pod.
- Aeron keeps its log buffers in `/dev/shm`, which is 64 MiB in a pod. The default 16 MiB term (48 MiB per buffer) would run out of space, so the chart appends `term-length=1m` to both channels, which keeps each buffer at about 3 MiB.
- Server and gateway each run one replica with the `Recreate` strategy. The server keeps all auction state in memory on one thread, so a restart starts the auction again. A second gateway would subscribe to `auction/cmd/+` as well and handle every command twice.
- When the server pod restarts, the gateway logs `lost connection to auction server, reconnecting`, then `gateway READY` again once the new pod is up (about 2 s). Requests in that window get `SERVER_UNAVAILABLE`.

## Troubleshooting

```bash
kubectl -n live-auction get pods -o wide
kubectl -n live-auction logs deploy/live-auction-gateway   # look for "gateway READY"
kubectl -n live-auction logs deploy/live-auction-server
helm test live-auction -n live-auction --logs
```

| Symptom | Cause / fix |
|---|---|
| `ErrImageNeverPull` / `ImagePullBackOff` for `auction-*` | The image was not loaded into that node: rerun `up.sh` (with `SKIP_BUILD=1` if the jars are current). |
| `ctr: content digest ... not found` | A multi-arch image saved for the wrong platform; `up.sh` saves only the node's architecture. |
| `forward.sh` says a port is in use | Something local already listens on 8080/8083/18083 (`docker compose` EMQX, a local gateway): stop it or set `LOCAL_*_PORT`. |
| FE shows "Disconnected" | The 8083 forward is not running, or the page was opened with a different port without `?broker=`. |
| `http://<Tailscale/LAN IP>:8080` does not answer | `forward.sh` binds only to localhost: use `EXPOSE=1 ./scripts/k8s/up.sh`. |
| First `helm test` attempt says `no reply within 30s` | On a first install the gateway starts before EMQX has been pulled, and its first MQTT connect can take 60 s to fail before it retries. `up.sh` runs the test up to 3 times. |
| `helm test` gets `SERVER_UNAVAILABLE` | The gateway has not finished the Aeron handshake: check that the server pod is running, and the gateway log. |
