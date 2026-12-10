# Live Auction RPC: Aeron + SBE + EMQX

Port of the [Aeron Cookbook RPC sample](https://github.com/aeron-io/aeron-cookbook-code/tree/main/aeron-core/src/main/java/com/aeroncookbook/aeron/rpc) to a Maven multi-module project, extended into a **realtime auction**: the browser bids through MQTT, a gateway forwards to the Aeron server with SBE, and results are broadcast back to every open tab.

## Architecture

![Live auction architecture](docs/architecture.svg)

1. A browser tab publishes a JSON command (`PLACE_BID`, `GET_SNAPSHOT`) to `auction/cmd/{bidderId}` over MQTT/WebSocket.
2. EMQX delivers it to **auction-gateway**, which validates it, assigns a correlation id and sends an SBE request to **auction-server** over Aeron UDP (port 2000).
3. The server applies it to the auction book on its single agent thread and answers on the return channel (port 2001) that the gateway opened with a `ConnectRequest`, as in the cookbook sample.
4. The gateway publishes the answer to `auction/reply/{bidderId}` (only the sender sees it). Lot changes go to `auction/events`, which EMQX broadcasts to every open tab.
5. The gateway also serves the static FE on `http://localhost:8080`.

The diagram source is [`docs/architecture.html`](docs/architecture.html), drawn with the diagram-design skill; `docs/architecture.svg` is exported from it.

### Modules

- **auction-server**:
  - One agent thread owns all auction state.
  - Rules:
    - The minimum bid is the starting price, or the current price plus the increment.
    - Ties go to the bid that arrived first.
    - The current leader cannot outbid themselves.
    - Anti-sniping: a bid in the last N seconds extends the lot by N seconds.
    - Lots close automatically.
- **auction-gateway**: plays the cookbook client's role.
  - Runs the connect handshake without blocking, and reconnects when the server restarts.
  - Turns JSON on `auction/cmd/{bidderId}` into SBE requests.
  - Answers only the sender on `auction/reply/{bidderId}`.
  - Broadcasts `LOT_UPDATED` / `LOT_CLOSED` on `auction/events`.
  - Serves the FE at `http://localhost:8080`.
- **auction-protocol**: the SBE schema (`src/main/resources/sbe/auction-schema.xml`). Codecs are generated at build time.
- **frontend**: static HTML/JS (MQTT.js from a CDN), with no build step.
- **auction-e2e**: integration and end-to-end tests that run server and gateway together.

The spec (requirements, design, test plan, tasks) lives in `.claude/specs/live-auction-rpc/`.

## Requirements

- JDK 25+ (the build fails on older JDKs).
- Docker, for EMQX and the integration tests.
- Node 24, only for the FE logic tests.

## Run

```bash
./mvnw package -DskipTests
docker compose up -d                       # EMQX: 1883 MQTT, 8083 MQTT/WebSocket, 18083 dashboard (admin/public)

export JDK_JAVA_OPTIONS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"
java -jar auction-server/target/auction-server.jar      # terminal 1
java -jar auction-gateway/target/auction-gateway.jar    # terminal 2
```

Open `http://localhost:8080` in two tabs. Use two different origins (for example `localhost` and `127.0.0.1`) or a private window, so the tabs get different names. Ctrl+C stops each process cleanly.

### On Kubernetes (Docker Desktop / kind)

The Helm chart `deploy/helm/live-auction` installs the server, the gateway and EMQX (official EMQX chart) into the `live-auction` namespace:

```bash
./scripts/k8s/up.sh        # build jars + images, load them into the nodes, helm install, helm test
./scripts/k8s/forward.sh   # http://localhost:8080 (UI), 8083 (MQTT/WS), 18083 (EMQX dashboard)
./scripts/k8s/down.sh      # uninstall
```

Stop the local `docker compose` EMQX and jars first, since they use the same local ports. Details, chart values and troubleshooting: [docs/kubernetes.md](docs/kubernetes.md).

## Configuration

Set environment variables; a system property `-Dauction.x.y` overrides `AUCTION_X_Y`.

| Variable | Default |
|---|---|
| `AUCTION_SERVER_URI` | `aeron:udp?endpoint=localhost:2000` |
| `AUCTION_GATEWAY_URI` | `aeron:udp?endpoint=localhost:2001` |
| `AUCTION_STREAM_ID` | `1001` |
| `AUCTION_LOTS` | 3 sample lots, format `id\|name\|startingPrice\|minIncrement\|durationSeconds;...` |
| `AUCTION_ANTI_SNIPING_MS` | `10000` |
| `AUCTION_MQTT_URL` | `tcp://localhost:1883` |
| `AUCTION_MQTT_CLIENT_ID` | `auction-gateway` |
| `AUCTION_REQUEST_TIMEOUT_MS` | `2000` |
| `AUCTION_HTTP_PORT` | `8080` |
| `AUCTION_AERON_DIR` | Aeron default directory + `-server` / `-gateway` |

The FE connects to `ws://<host>:8083/mqtt`; override it with `?broker=ws://host:port/mqtt`.

## Test

```bash
./mvnw verify && node --test 'frontend/test/**/*.test.mjs'     # full suite (Testcontainers starts EMQX)

./mvnw -q -pl auction-server -am test -Dtest=AuctionBookTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -q -pl auction-e2e -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=AeronRpcIT
```

Unit tests are named `*Test` (Surefire). Integration tests over real Aeron UDP and EMQX are named `*IT` (Failsafe).

## Messages

| Direction | Topic | Payload |
|---|---|---|
| FE → gateway | `auction/cmd/{bidderId}` | `{"type":"PLACE_BID","requestId","lotId","amount","bidderName"}`, `{"type":"GET_SNAPSHOT","requestId"}` |
| gateway → one FE | `auction/reply/{bidderId}` | `BID_ACCEPTED`, `BID_REJECTED` (`reason`, `minNextBid`), `SNAPSHOT`, `ERROR` (`INVALID_REQUEST`, `TIMEOUT`, `SERVER_UNAVAILABLE`, `SERVER_BUSY`) |
| gateway → all FEs | `auction/events` | `LOT_UPDATED`, `LOT_CLOSED` |

Between gateway and server, every message is SBE: `ConnectRequest`, `PlaceBidRequest`, `BidAccepted`, `BidRejected`, `SnapshotRequest`, `LotSnapshot`, `LotUpdated`, `LotClosed`.

Not in scope: authentication (bidderId is self-declared), persistence across server restarts, and multiple gateways.
