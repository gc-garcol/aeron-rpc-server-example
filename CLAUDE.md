# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Status

Implemented from the specs in `.claude/specs/` (`requirements.md`, `design.md`, `test-plan.md`, `tasks.md`, in Vietnamese): `live-auction-rpc` (the base system) and `create-lot` (users list lots from the FE with `CREATE_LOT`). New features follow the same `spec` skill flow (test first). Each task gets its own short commit with no co-author line, prefixed with the spec name and task id (`create-lot/6: ...`). README.md has the run instructions.

`.gitignore` ignores everything in `.claude/` except `.claude/specs/`, so spec files are committed like any other file.

## What this is

A Maven port of the Aeron cookbook RPC sample (`aeron-io/aeron-cookbook-code`, `aeron-core/.../aeron/rpc`), extended into a realtime **live auction**:

```
Browser --MQTT/WS--> EMQX --MQTT--> auction-gateway --Aeron UDP + SBE--> auction-server
Browser <--WS broadcast-- EMQX <--MQTT-- auction-gateway <--Aeron UDP + SBE-- auction-server
```

- `auction-server`: one Aeron agent thread owns all auction state (`AuctionBook`: bid rules, anti-sniping, lot closing). Time comes from an injected Agrona `EpochClock`.
- `auction-gateway`: the Aeron "client" from the original sample. It bridges MQTT JSON to SBE.
  - Paho callbacks only enqueue into a `ManyToOneConcurrentArrayQueue`. All logic (`GatewayBridge`, `PendingRequests`) runs on the agent thread, so it is lock-free.
  - Replies go to `auction/reply/{bidderId}`. Broadcasts go to `auction/events`.
  - It also serves `frontend/` over HTTP.
- `auction-protocol`: the SBE schema (`src/main/resources/sbe/auction-schema.xml`). Codecs are generated into `target/generated-sources/sbe` at build time and are never committed. This module also holds `MessageSink` / `AeronSender`.
- `auction-e2e`: test-only module (`*IT`). It is the only place where server and gateway run together, because those two modules must not depend on each other.
- `frontend/`: static HTML/JS with MQTT.js and no build step. Pure logic lives in `js/auction-state.js` and is tested with `node --test`.

Conventions decided in the design:
- Agents never block in `doWork`: connection setup is a non-blocking state machine.
- Correlation ids are `int64`. Money is `int64` (VND).
- Unknown `templateId` or `schemaId` is logged and skipped.
- Lot input limits live once in `auction-protocol` `LotLimits` (gateway and server both check); `frontend/js/auction-state.js` copies them as `LOT_LIMITS`.
- SBE group var data must be read/written in full and in declaration order (e.g. `sellerId`, `sellerName` in `LotSnapshot`), or the next entry decodes at the wrong offset.

## Toolchain

- Java 25 (`release 25`, enforced), Maven via `./mvnw`, Node 24 for frontend tests, Docker for EMQX (Testcontainers and `docker compose`).
- Agrona/Aeron need these JVM flags (already in the Surefire/Failsafe argLine and `.mvn/jvm.config`; pass them yourself when running jars):
  `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED`

## Commands

```bash
./mvnw verify && node --test 'frontend/test/**/*.test.mjs'        # full suite (unit *Test via Surefire, *IT via Failsafe)

# single unit test
./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false
# single integration test
./mvnw -q -pl <module> -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=<Class>

export JDK_JAVA_OPTIONS="<flags above>"          # zsh does not word-split $VARS, so pass the flags this way
docker compose up -d                                # EMQX: 1883 TCP, 8083 WS, 18083 dashboard
java -jar auction-server/target/auction-server.jar
java -jar auction-gateway/target/auction-gateway.jar   # then open http://localhost:8080
```

Kubernetes (Docker Desktop, kind provisioner, or Rancher Desktop with containerd, picked by kube context; chart `deploy/helm/live-auction`, guide `docs/kubernetes.md`):
```bash
./scripts/k8s/up.sh       # mvn package, docker build, load images into nodes, helm upgrade --install, helm test
./scripts/k8s/forward.sh  # port-forward 8080 / 8083 / 18083
./scripts/k8s/down.sh
EXPOSE=1 ./scripts/k8s/up.sh   # gateway + EMQX as LoadBalancer: Docker Desktop publishes them on all host IPs (LAN/Tailscale), no port-forward
```

Gotchas:
- `ClassFormatError: Extra bytes at the end of class file` means IntelliJ wrote into `target/` during a Maven run; rerun with `./mvnw clean verify`.
- Agents must never block in `doWork` (the cookbook's `while (!isConnected())` loops were deliberately removed).
- The shade plugin uses `outputFile`, so the main artifact stays thin; otherwise `auction-e2e` gets duplicate classes.
- `HttpClient` against the EMQX REST API needs HTTP/1.1 (h2c upgrade → EOF).
- Background processes started from a non-interactive shell ignore SIGINT; use SIGTERM to stop them.
- Docker Desktop's kind nodes do not see local images and are hidden from `docker ps`, but `docker exec <node> ctr -n k8s.io images import -` works. Save with `--platform linux/<node arch>`, otherwise multi-arch images fail with "content digest not found".
- In k8s, Aeron log buffers live in the pod's 64 MiB `/dev/shm`, so the chart appends `term-length=1m` to the channels. The gateway advertises its pod IP as the return channel; it reaches the server through a ClusterIP Service.
- `kubectl port-forward` binds only to localhost, so Tailscale/LAN clients need `EXPOSE=1` (LoadBalancer Services).
- `helm test` (GET_SNAPSHOT over mosquitto) is the end-to-end check in the cluster: only a working Aeron link yields `SNAPSHOT`.

Configuration comes from env vars `AUCTION_*` (system property `auction.*` takes precedence; `AUCTION_MAX_OPEN_LOTS` → `auction.max.open.lots`). The full table is in README.md.
