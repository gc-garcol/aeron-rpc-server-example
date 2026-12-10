# Live Auction RPC: Aeron + SBE + EMQX

Port of the [Aeron Cookbook RPC sample](https://github.com/aeron-io/aeron-cookbook-code/tree/main/aeron-core/src/main/java/com/aeroncookbook/aeron/rpc) to a Maven multi-module project, extended into a **realtime auction**: the browser bids through MQTT, a gateway forwards to the Aeron server with SBE, and results are broadcast back to every open tab.

## Architecture

![Live auction architecture](docs/architecture.svg)

1. A browser tab publishes a JSON command (`PLACE_BID`, `CREATE_LOT`, `GET_SNAPSHOT`) to `auction/cmd/{bidderId}` over MQTT/WebSocket.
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

## Detailed design

### auction-server

**Threads.** `ServerRuntime` starts an embedded media driver (`ThreadingMode.SHARED`), an Aeron client and **one** agent thread (`AgentRunner` with `SleepingMillisIdleStrategy(1)`). All auction state is touched only from that agent thread, so there are no locks.

| Class | Role |
|---|---|
| `ServerRuntime` | Wiring: media driver + Aeron + `AgentRunner`. Shared by `ServerMain` and the integration tests. |
| `transport/ServerAgent` | The duty cycle. Owns the subscription on port 2000 and the return publication to the gateway. |
| `transport/ServerAdapter` | Aeron `FragmentHandler`, wrapped in a `FragmentAssembler` so large snapshots arrive whole. |
| `transport/ServerMessageHandler` | Checks the SBE header, decodes the request, calls `AuctionBook`, encodes the answer. Decoders, encoders and the output buffer are reused, so the hot path does not allocate. |
| `domain/AuctionBook`, `Lot` | The auction engine: bid rules, anti-sniping, closing. Time is passed in (`EpochClock`), so the rules are deterministic in tests. |
| `protocol/AeronSender` | `MessageSink` over a `Publication`. Retries `BACK_PRESSURED` / `ADMIN_ACTION` at most 3 times, gives up at once on `NOT_CONNECTED` / `CLOSED`. Never blocks for long. |

**Duty cycle** (`ServerAgent.doWork`):

1. `subscription.poll(assembler, 10)`: handle up to 10 incoming messages.
2. `attachReturnChannelWhenConnected()`: if a `ConnectRequest` created a return publication and it is now connected, make it the response sink.
3. `handler.onTimer()`: `AuctionBook.closeExpired(now)` closes lots whose `endsAt` has passed and sends one `LotClosed` per lot.

**Return channel.** A `ConnectRequest` carries the gateway's URI and stream (`aeron:udp?endpoint=localhost:2001`, `1001`). The server closes any old publication, opens a new `ExclusivePublication` to that URI and keeps it as *pending*. Unlike the cookbook sample it does not wait in a loop: a later duty cycle attaches it once `isConnected()`. Until then, responses are dropped with a warning (the gateway times them out). A gateway restart simply sends a new `ConnectRequest`, which replaces the old channel.

**Bid rules** (`AuctionBook.placeBid`), checked in this order; the first failure is the reject reason:

| Check | Reject reason |
|---|---|
| `amount <= 0` | `INVALID_AMOUNT` |
| lot id not known | `UNKNOWN_LOT` (`minNextBid` = 0) |
| lot closed, or `now >= endsAt` | `LOT_CLOSED` |
| bidder listed this lot | `OWN_LOT` |
| bidder is already the leader | `ALREADY_LEADING` |
| `amount < minNextBid` (starting price if no bid yet, else current price + increment) | `BID_TOO_LOW` |

On accept, the lot takes the new price and leader and `bidCount++`. If `endsAt - now <= antiSnipingMs`, the lot is extended to `now + antiSnipingMs` and `extended = true`. The server then sends **two** messages on the same publication, in order: `BidAccepted` (the answer, with the correlation id) and `LotUpdated` (the event for everyone). A reject sends only `BidRejected`.

**Creating a lot** (`AuctionBook.createLot`). A user can list a lot from the FE while the system runs (`CREATE_LOT`). The gateway checks the input with `LotLimits` from `auction-protocol` (name 1..64 characters, prices 1..10^15, duration 10 s..24 h) and the server checks it again, because it trusts nobody who can send SBE. The server rejects with `INVALID_LOT`, or with `TOO_MANY_LOTS` when `AUCTION_MAX_OPEN_LOTS` lots are already open (or no lot id is left). Otherwise it opens the lot at `now`, with an id above every id it has held, and sends `LotCreated` (the answer) then `LotOpened` (the event for everyone). New lots follow the same bid rules, anti-sniping and closing as configured ones; the seller cannot bid on their own lot.

Unknown `schemaId` or `templateId`, and messages shorter than the 8-byte header, are logged and skipped.

### auction-gateway

**Threads.**

| Thread | Does |
|---|---|
| Paho MQTT callback | `messageArrived` takes the bidderId from the topic and puts an `InboundCommand` on a `ManyToOneConcurrentArrayQueue` (capacity 4096). Nothing else. If the queue is full it answers `SERVER_BUSY` right away. |
| Gateway agent | Everything else: connect state machine, parsing, correlation, SBE encode/decode, timeouts, MQTT publish. Single thread, so `PendingRequests` needs no locks. |
| HTTP | JDK `com.sun.net.httpserver.HttpServer` serving `frontend/` (copied into the jar as `web/`). |
| Media driver | Embedded, `SHARED` mode, its own Aeron directory (`...-gateway`). |

| Class | Role |
|---|---|
| `GatewayRuntime` | Wiring: media driver, Aeron, MQTT, queue, agent, HTTP server. `offerCommand` is the bridge from the Paho thread to the agent. |
| `mqtt/PahoMqttPort` | Paho async client. Retries the first connect every 2 s, then relies on auto-reconnect; every (re)connect re-subscribes to `auction/cmd/+` with QoS 1. |
| `aeron/GatewayAgent` | The duty cycle and the connect state machine. Owns the publication to the server (port 2000) and the subscription on the return channel (port 2001). |
| `command/FeCommandParser` | Strict JSON → `FeCommand.PlaceBid` / `GetSnapshot`. bidderId must match `[A-Za-z0-9_-]{1,64}`, requestId 1..64 chars, bidderName 1..32 code points, `lotId` int, `amount` long. |
| `core/GatewayBridge` | Routes FE commands to the server and server messages back to MQTT. Guarantees **exactly one reply per command**. |
| `core/PendingRequests` | `correlationId → (bidderId, requestId, deadline)`. Ids count up from 1; deadline = now + `AUCTION_REQUEST_TIMEOUT_MS`. |
| `aeron/RequestEncoder`, `aeron/GatewayAdapter` | SBE encode (one reused buffer) and decode (behind a `FragmentAssembler`). |
| `json/ReplyJson` | Builds the JSON sent to the FE. |

**Connect state machine** (`GatewayAgent.advanceConnection`, never blocks):

```
AWAITING_OUTBOUND_CONNECT --publication connected--> SEND_CONNECT_REQUEST
SEND_CONNECT_REQUEST      --ConnectRequest sent----> AWAITING_INBOUND_CONNECT
AWAITING_INBOUND_CONNECT  --subscription connected-> READY
AWAITING_INBOUND_CONNECT  --no return channel after 2 s--> SEND_CONNECT_REQUEST (resend)
any state                 --publication lost-------> AWAITING_OUTBOUND_CONNECT
READY                     --publication or subscription lost--> AWAITING_OUTBOUND_CONNECT
                                                     (all pending requests get SERVER_UNAVAILABLE)
```

**Duty cycle** (`GatewayAgent.doWork`):

1. `advanceConnection()`.
2. If `READY`: `subscription.poll(assembler, 10)` for answers and events from the server.
3. `commands.drain(..., 64)`: up to 64 FE commands per cycle, each through `GatewayBridge.onCommand`.
4. `bridge.onTimer()`: every pending request past its deadline gets a `TIMEOUT` reply.

**Where each FE error comes from:**

| Code | Raised by | When |
|---|---|---|
| `INVALID_REQUEST` | `GatewayBridge.onCommand` | `FeCommandParser` rejects the payload. Nothing is sent to the server. A bad bidderId in the topic is dropped silently, since there is no valid reply topic. |
| `SERVER_UNAVAILABLE` | `GatewayBridge` | Agent not `READY`, `AeronSender.send` failed, or the link dropped while the request was pending. |
| `TIMEOUT` | `GatewayBridge.onTimer` | No answer before the deadline. A late answer is then logged and ignored, because its correlation id is gone. |
| `SERVER_BUSY` | `GatewayRuntime.offerCommand` | Command queue full (Paho thread). |

## Flow of one command: `PLACE_BID`

Setup (default lots): lot 1 is *1920 Swiss pocket watch*, starting price 1,000,000, increment 50,000. Bob already leads at 1,000,000, so `minNextBid` = 1,050,000 and about 4 minutes are left. Alice (bidderId `b-7f3a9c`) bids 1,050,000 from her tab.

![PLACE_BID flow swimlane](docs/place-bid-flow.svg)

Each lane is a process or thread. Each box names the class and method that runs that step. The diagram source is [`docs/place-bid-flow.html`](docs/place-bid-flow.html), drawn with the diagram-design skill. `docs/place-bid-flow.svg` is exported from it. The steps below use the same numbers as the boxes.

**1. Browser → EMQX.** `app.js` gives the command a `requestId` (`{bidderId}-{seq}`) and publishes it with QoS 1:

```
topic:   auction/cmd/b-7f3a9c
payload: {"type":"PLACE_BID","lotId":1,"amount":1050000,"bidderName":"Alice","requestId":"b-7f3a9c-4"}
```

**2–3. EMQX → gateway (Paho thread).** The gateway is subscribed to `auction/cmd/+`. `PahoMqttPort.messageArrived` strips the prefix (bidderId = `b-7f3a9c`) and calls `GatewayRuntime.offerCommand`, which puts `InboundCommand("b-7f3a9c", bytes)` on the queue and returns. No parsing happens on this thread.

**4. Gateway agent: validate, correlate, encode, send.** In the next duty cycle `commands.drain` hands the command to `GatewayBridge.onCommand`:

- `FeCommandParser.parse` → `PlaceBid(bidderId="b-7f3a9c", requestId="b-7f3a9c-4", lotId=1, amount=1050000, bidderName="Alice")`.
- State is `READY`, so continue (otherwise: `SERVER_UNAVAILABLE`).
- `PendingRequests.register` → `correlationId = 42`, deadline = now + 2000 ms.
- `RequestEncoder.placeBid` writes a 49-byte SBE message:

  | Part | Bytes | Value |
  |---|---|---|
  | header | 8 | blockLength=20, templateId=2 (`PlaceBidRequest`), schemaId=1, version=0 |
  | `correlationId` int64 | 8 | 42 |
  | `lotId` int32 | 4 | 1 |
  | `amount` int64 | 8 | 1050000 |
  | `bidderId` var | 4 + 8 | `b-7f3a9c` |
  | `bidderName` var | 4 + 5 | `Alice` |

- `AeronSender.send` offers it to the publication `aeron:udp?endpoint=localhost:2000`. If the offer fails, the pending entry is removed and Alice gets `SERVER_UNAVAILABLE`.

**5. Server agent: decode and apply.** `subscription.poll` → `FragmentAssembler` → `ServerAdapter` → `ServerMessageHandler.onMessage`. The header has schemaId 1 and templateId 2, so `onPlaceBid` decodes the fields and calls `AuctionBook.placeBid(1, "b-7f3a9c", "Alice", 1050000, now)`:

- amount > 0, lot 1 exists, lot open, leader is Bob (not Alice), 1,050,000 >= `minNextBid` 1,050,000 → **accepted**.
- Lot 1 is now: price 1,050,000, leader Alice, `bidCount` 2, `minNextBid` 1,100,000.
- About 240 s are left, more than 10 s, so no anti-sniping extension (`extended = false`).

**5 (cont.). Server → gateway.** Through the return publication (port 2001), in this order:

```
BidAccepted { correlationId=42, lotId=1, amount=1050000, endsAtMs=<epoch ms> }
LotUpdated  { lotId=1, currentPrice=1050000, minNextBid=1100000, endsAtMs=<epoch ms>,
              bidCount=2, extended=F, leaderId="b-7f3a9c", leaderName="Alice" }
```

**6. Gateway agent: back to MQTT.** `subscription.poll` → `GatewayAdapter` decodes each message:

- `BidAccepted` → `GatewayBridge.onBidAccepted` → `pending.complete(42)` finds `(b-7f3a9c, "b-7f3a9c-4")` and publishes the answer to that bidder only:
  ```
  auction/reply/b-7f3a9c  {"type":"BID_ACCEPTED","requestId":"b-7f3a9c-4","lotId":1,"amount":1050000,"endsAt":<epoch ms>}
  ```
- `LotUpdated` → `onLotUpdated` publishes to every tab (no correlation needed):
  ```
  auction/events  {"type":"LOT_UPDATED","lotId":1,"currentPrice":1050000,"minNextBid":1100000,
                   "leaderId":"b-7f3a9c","leaderName":"Alice","endsAt":<epoch ms>,"bidCount":2,"extended":false}
  ```

**7–8. EMQX → browsers.** Only Alice's tab is subscribed to `auction/reply/b-7f3a9c`, so only it receives `BID_ACCEPTED` and shows a "Bid placed" toast. Every tab, Bob's included, applies `LOT_UPDATED` through `auction-state.js` (`applyEvent`) and re-renders lot 1: new price, leader Alice, next minimum 1,100,000.

**Other outcomes of the same command:**

- **Rejected.** Charlie then bids 1,070,000. The server answers only `BidRejected { reason=BID_TOO_LOW, minNextBid=1100000 }`. Charlie gets `BID_REJECTED` on his reply topic; there is no `LOT_UPDATED`.
- **Anti-sniping.** If Alice had bid with 6 s left, `endsAt` becomes now + 10 s and `LOT_UPDATED` has `"extended": true`.
- **Invalid JSON or fields.** Stopped at step 4 with `INVALID_REQUEST`; the server never sees it.
- **Server down.** Gateway not `READY` → `SERVER_UNAVAILABLE` at step 4. If the server dies after step 4, the request gets `SERVER_UNAVAILABLE` when the link drops, or `TIMEOUT` after 2 s.

`GET_SNAPSHOT` follows the same path with `SnapshotRequest` → `LotSnapshot` (a repeating group of lots). It does not change state, so there is no broadcast; only the requester gets `SNAPSHOT`.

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

### From IntelliJ IDEA

1. **SDK**: *File → Project Structure → Project*, set *SDK* to a JDK 25 and *Language level* to 25.
2. **Generated sources**: the SBE codecs only exist after a Maven build. Run `./mvnw generate-sources` (or *Maven tool window → Generate Sources and Update Folders*) once, and again after changing `auction-schema.xml`.
3. **Run configurations**: create an *Application* configuration for `com.example.auction.server.ServerMain` (module `auction-server`) and one for `com.example.auction.gateway.GatewayMain` (module `auction-gateway`). The *VM options* field is hidden by default: click *Modify options → Add VM options*, then paste:

   ```
   --add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED
   ```

   `AUCTION_*` variables go in *Environment variables* of the same dialog (or `-Dauction.x.y=...` in *VM options*).
4. **Tests**: IntelliJ reuses the Surefire `argLine` for JUnit runs when *Settings → Build, Execution, Deployment → Build Tools → Maven → Running Tests → argLine* is ticked (the default). If a test fails with `InaccessibleObjectException` or an `Unsafe` warning, put the same flags in *Run → Edit Configurations → Edit configuration templates → JUnit → VM options*, so every new test run gets them.

Without these flags Agrona fails at startup with `InaccessibleObjectException` (`--add-opens`), and Java 25 prints `sun.misc.Unsafe` / native-access warnings. If a run fails with `ClassFormatError: Extra bytes at the end of class file`, IntelliJ and Maven wrote into `target/` at the same time: run `./mvnw clean verify`.

### On Kubernetes (Docker Desktop / kind)

The Helm chart `deploy/helm/live-auction` installs the server, the gateway and EMQX (official EMQX chart) into the `live-auction` namespace:

```bash
./scripts/k8s/up.sh        # build jars + images, load them into the nodes, helm install, helm test
./scripts/k8s/forward.sh   # http://localhost:8080 (UI), 8083 (MQTT/WS), 18083 (EMQX dashboard)
./scripts/k8s/down.sh      # uninstall

EXPOSE=1 ./scripts/k8s/up.sh   # LoadBalancer Services instead: reachable on LAN/Tailscale IPs, no forward.sh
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
| `AUCTION_MAX_OPEN_LOTS` | `50` (open lots allowed when a user lists a new lot) |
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
| FE → gateway | `auction/cmd/{bidderId}` | `{"type":"PLACE_BID","requestId","lotId","amount","bidderName"}`, `{"type":"CREATE_LOT","requestId","name","startingPrice","minIncrement","durationSeconds","sellerName"}`, `{"type":"GET_SNAPSHOT","requestId"}` |
| gateway → one FE | `auction/reply/{bidderId}` | `BID_ACCEPTED`, `BID_REJECTED` (`reason`, `minNextBid`), `LOT_CREATED` (`lotId`, `endsAt`), `LOT_REJECTED` (`reason`: `INVALID_LOT`, `TOO_MANY_LOTS`), `SNAPSHOT` (each lot has `sellerId`, `sellerName`, empty for configured lots), `ERROR` (`INVALID_REQUEST`, `TIMEOUT`, `SERVER_UNAVAILABLE`, `SERVER_BUSY`) |
| gateway → all FEs | `auction/events` | `LOT_UPDATED`, `LOT_CLOSED`, `LOT_OPENED` (same fields as a lot in `SNAPSHOT`) |

Between gateway and server, every message is SBE (schema version 1): `ConnectRequest`, `PlaceBidRequest`, `BidAccepted`, `BidRejected`, `SnapshotRequest`, `LotSnapshot`, `LotUpdated`, `LotClosed`, `CreateLotRequest`, `LotCreated`, `LotRejected`, `LotOpened`. Gateway and server are always deployed at the same version.

Not in scope: authentication (bidderId is self-declared), persistence across server restarts, multiple gateways, and editing or cancelling a listed lot.
