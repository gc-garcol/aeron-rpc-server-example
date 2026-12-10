# Design Document – Live Auction RPC (Aeron + SBE + EMQX)

## Overview

Port ví dụ RPC trong `aeron-cookbook-code` sang Maven multi-module và mở rộng thành hệ thống đấu giá realtime.

Bản gốc có những điểm cần sửa khi port:

| Bản gốc | Vấn đề | Bản mới |
|---|---|---|
| `blockingOpenConnection` / `awaitConnected` gọi vòng `while` ngay trong `doWork` | Chặn agent thread, không xử lý được gì khác | Duty cycle không chặn: mỗi trạng thái chỉ kiểm tra rồi trả về, state machine tự tiến lên ở các vòng sau |
| Server gọi `barrier.signal()` sau response đầu tiên | Chỉ phục vụ được 1 request | Chạy mãi, chỉ tắt khi có SIGINT/SIGTERM (`ShutdownSignalBarrier`) |
| Correlation là chuỗi UUID (`varString`) | Tạo rác, kích thước thay đổi | `int64` tăng dần do Gateway sinh |
| `offer` thử lại 3 lần, thất bại thì bỏ qua không báo | Mất message mà không ai biết | `AeronSender` thử lại có giới hạn, trả về `boolean`; bên gọi quyết định báo lỗi |
| Hằng số cứng trong `Constants` | Không cấu hình được | Record `*Config` đọc từ env/system property, có giá trị mặc định |

Phiên bản thư viện (Maven Central, 12/2026):

| Thư viện | Phiên bản |
|---|---|
| `io.aeron:aeron-all` | 1.54.4 |
| `uk.co.real-logic:sbe-tool` | 1.42.1 |
| `org.agrona:agrona` | đi kèm Aeron |
| `org.eclipse.paho:org.eclipse.paho.client.mqttv3` | 1.2.5 |
| `com.fasterxml.jackson.core:jackson-databind` | 2.x mới nhất |
| `slf4j` / `logback` | 2.0.20 / 1.5.x |
| Test: JUnit Jupiter | 6.1.3 |
| Test: AssertJ | 3.27.7 |
| Test: Awaitility | 4.x |
| Test: Testcontainers | 2.0.5 |
| Broker (docker) | `emqx/emqx:5.10.x` |
| FE (CDN) | `mqtt` (MQTT.js) 5.x |

Java: **25 (LTS)**, `maven.compiler.release=25`. Maven Enforcer `requireJavaVersion [25,)` chặn build trên JDK cũ hơn. Code dùng record, sealed interface và pattern matching `switch` trên sealed type (ví dụ `BidOutcome`).

Cờ JVM cho Agrona/Aeron trên JDK 25:
- `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED` và `--add-opens java.base/sun.nio.ch=ALL-UNNAMED`: theo hướng dẫn của Aeron.
- `--sun-misc-unsafe-memory-access=allow`: từ JDK 24 (JEP 498), dùng `sun.misc.Unsafe` sẽ in cảnh báo. Agrona vẫn dùng Unsafe nên cần cờ này.
- `--enable-native-access=ALL-UNNAMED`.

Các cờ này được đặt trong argLine của Surefire/Failsafe, trong `.mvn/jvm.config` (cho exec SbeTool) và trong lệnh chạy jar của README. Manifest chỉ hỗ trợ `Add-Opens` và `Enable-Native-Access`, nên cờ Unsafe phải truyền trên dòng lệnh.

## Architecture

```mermaid
flowchart LR
  subgraph Browser["Browser (n tab)"]
    FE[index.html + app.js<br/>MQTT.js]
  end
  EMQX[(EMQX<br/>1883 TCP / 8083 WS)]
  subgraph GW["auction-gateway (JVM)"]
    PAHO[PahoMqttPort<br/>MQTT callback thread]
    Q[[ManyToOneConcurrentArrayQueue]]
    GA[GatewayAgent<br/>agent thread]
    PR[PendingRequests]
    HTTP[StaticFileServer :8080]
  end
  subgraph SV["auction-server (JVM)"]
    SA[ServerAgent<br/>agent thread]
    BOOK[AuctionBook]
  end
  FE -- "auction/cmd/{bidderId} (JSON)" --> EMQX --> PAHO --> Q --> GA
  GA -- "UDP :2000 SBE PlaceBid/Snapshot" --> SA --> BOOK
  SA -- "UDP :2001 SBE Accepted/Rejected/Snapshot/LotUpdated/LotClosed" --> GA
  GA -- "auction/reply/{bidderId}" --> PAHO
  GA -- "auction/events" --> PAHO --> EMQX -- "WS broadcast" --> FE
  HTTP -. "GET / (static)" .-> FE
```

Luồng một lần đặt giá:

```mermaid
sequenceDiagram
  participant A as FE tab A
  participant B as FE tab B
  participant E as EMQX
  participant G as Gateway
  participant S as Server
  A->>E: PUB auction/cmd/bidA {PLACE_BID, requestId:"r1", lotId:1, amount:1_200_000}
  E->>G: deliver
  G->>G: validate, correlation=42, pending[42]={bidA,"r1",deadline}
  G->>S: SBE PlaceBidRequest(corr=42,...)
  S->>S: AuctionBook.placeBid (single thread)
  S->>G: SBE BidAccepted(corr=42)
  S->>G: SBE LotUpdated(lot 1)
  G->>E: PUB auction/reply/bidA {BID_ACCEPTED, requestId:"r1"}
  G->>E: PUB auction/events {LOT_UPDATED,...}
  E-->>A: reply + event
  E-->>B: event
```

Một lần bid bị từ chối chỉ tạo ra `BidRejected`. Gateway chỉ publish lên `auction/reply/{bidderId}`, nên tab khác không thấy gì (req 6.4).

### Cấu trúc project

```
aeron-rpc-server-example/
├── pom.xml                       # parent: dependencyManagement, pluginManagement, modules
├── mvnw, mvnw.cmd, .mvn/wrapper/
├── docker-compose.yml            # EMQX
├── README.md
├── frontend/                     # FE tĩnh (req 6.8)
│   ├── index.html
│   ├── css/style.css
│   ├── js/auction-state.js       # logic thuần (reducer, format, gợi ý giá) - ES module
│   ├── js/app.js                 # wiring MQTT.js + DOM
│   └── test/auction-state.test.mjs   # node --test
├── auction-protocol/
│   ├── pom.xml                   # exec-maven-plugin chạy SbeTool + build-helper add-source
│   ├── src/main/resources/sbe/auction-schema.xml
│   ├── src/main/java/com/example/auction/protocol/  MessageSink, AeronSender
│   └── src/test/java/com/example/auction/protocol/  CodecRoundTripTest, AeronSenderTest
├── auction-server/
│   ├── pom.xml                   # depends: auction-protocol; shade -> auction-server.jar
│   └── src/main/java/com/example/auction/server/
│       ├── ServerMain.java
│       ├── ServerConfig.java
│       ├── domain/   AuctionBook, Lot, LotView, LotStatus, BidOutcome, RejectReason, LotSpec, LotSpecParser  (enum domain riêng, không dùng enum SBE)
│       └── transport/ ServerAgent, ServerMessageHandler, ServerAdapter (FragmentHandler)
└── auction-gateway/
    ├── pom.xml                   # depends: auction-protocol; resources thêm ../frontend -> web/
    └── src/main/java/com/example/auction/gateway/
        ├── GatewayMain.java
        ├── GatewayConfig.java
        ├── command/  FeCommand (sealed), FeCommandParser, ValidationException
        ├── json/     ReplyJson (tạo payload JSON gửi FE)
        ├── core/     GatewayBridge, PendingRequests, PendingRequest, InboundCommand
        ├── aeron/    GatewayAgent (state machine kết nối), GatewayAdapter (FragmentHandler -> ServerMessageListener), ServerMessageListener, RequestEncoder
        ├── mqtt/     MqttPort (interface), PahoMqttPort
        └── http/     StaticFileServer
└── auction-e2e/                  # chỉ có test (*IT): phụ thuộc server + gateway ở scope test
    └── src/test/java/com/example/auction/e2e/  AeronRpcIT, AuctionE2EIT
```

Quyết định:
- **groupId `com.example.auction`**, artifact theo tên module. Không phụ thuộc Spring để giữ "chất" Aeron: chỉ có agent, codec và các phụ thuộc tối thiểu.
- **`MessageSink` + `AeronSender` nằm trong `auction-protocol`**: cả server và gateway đều cần, và req 1.2 cho phép hai module này chỉ phụ thuộc `auction-protocol`. Module này đã phụ thuộc Agrona/Aeron qua codec, nên không cần thêm module `common`.
- **Module `auction-e2e` chỉ chứa test.** Test tích hợp Aeron và test e2e cần chạy cả server lẫn gateway, nhưng req 1.2 cấm hai module này phụ thuộc nhau. Vì vậy các test đó nằm ở module riêng, phụ thuộc cả hai với scope `test`.
- **FE nằm trong `frontend/` ở gốc** và được copy vào jar gateway dưới `web/` bằng `<resource><directory>../frontend</directory><targetPath>web</targetPath><excludes>test/**</excludes>`. Gateway phục vụ bằng `com.sun.net.httpserver.HttpServer` của JDK, không cần thêm thư viện (req 7.3).

## Components and Interfaces

### auction-protocol

**Sinh codec SBE** (req 1.3): `exec-maven-plugin:java` ở phase `generate-sources`, mainClass `uk.co.real_logic.sbe.SbeTool`, các system property:
- `sbe.output.dir=${project.build.directory}/generated-sources/sbe`
- `sbe.target.language=Java`
- `sbe.validation.stop.on.error=true`
- `sbe.java.generate.interfaces=true`

`build-helper-maven-plugin:add-source` thêm thư mục đó vào source. Package sinh ra là `com.example.auction.protocol.sbe` (lấy từ attribute `package` của schema). Không có file sinh ra nào nằm trong `src/`.

```java
public interface MessageSink {              // seam: test dùng CapturingSink
    boolean send(DirectBuffer buffer, int offset, int length);
}
public final class AeronSender implements MessageSink {
    AeronSender(Offerer offerer, IdleStrategy retryIdle, int maxRetries);   // Offerer = (buf, off, len) -> long; production truyền publication::offer, test truyền lambda trả mã kết quả
    // retry khi BACK_PRESSURED / ADMIN_ACTION; trả false khi NOT_CONNECTED, CLOSED, MAX_POSITION_EXCEEDED hoặc hết lượt retry
}
```

### auction-server

```java
// domain – thuần Java, không biết Aeron/SBE
public final class AuctionBook {
    AuctionBook(List<LotSpec> specs, long startEpochMs, long antiSnipingMs);
    BidOutcome placeBid(int lotId, String bidderId, String bidderName, long amount, long nowMs);
    List<LotView> snapshot();
    List<LotView> closeExpired(long nowMs);   // trả về các lot vừa đóng (mỗi lot đúng 1 lần)
}
public sealed interface BidOutcome {
    record Accepted(LotView lot, boolean extended) implements BidOutcome {}
    record Rejected(int lotId, RejectReason reason, long minNextBid) implements BidOutcome {}
}
public record LotView(int lotId, String name, long startingPrice, long currentPrice, long minIncrement,
                      long endsAtMs, LotStatus status, int bidCount, String leaderId, String leaderName) {
    long minNextBid();  // bidCount==0 ? startingPrice : currentPrice + minIncrement
}
public record LotSpec(int lotId, String name, long startingPrice, long minIncrement, long durationMs) {}
public final class LotSpecParser { static List<LotSpec> parse(String s); } // "1|Đồng hồ cổ|1000000|50000|300;2|..."
```

Thứ tự kiểm tra trong `placeBid` (để kết quả xác định khi nhiều lỗi cùng lúc): `INVALID_AMOUNT` (amount ≤ 0) → `UNKNOWN_LOT` → `LOT_CLOSED` (status CLOSED **hoặc** `nowMs ≥ endsAtMs`, vì có thể bid đến trước khi timer kịp đóng lot trong cùng duty cycle) → `ALREADY_LEADING` → `BID_TOO_LOW`.

Anti-sniping (req 4.9): khi chấp nhận bid, nếu `endsAtMs - nowMs ≤ antiSnipingMs` thì `endsAtMs = nowMs + antiSnipingMs` và `extended = true`.

```java
// transport
public final class ServerMessageHandler {             // decode SBE -> AuctionBook -> encode SBE -> MessageSink
    ServerMessageHandler(AuctionBook book, EpochClock clock, ConnectionListener onConnect);
    void onMessage(DirectBuffer buf, int offset, int length);   // dispatch theo templateId
    int onTimer();                                    // closeExpired -> LotClosed; trả số việc đã làm
    void sink(MessageSink sink);                      // đặt khi có ConnectRequest
}
public final class ServerAdapter implements FragmentHandler { /* uỷ quyền cho handler.onMessage */ }
public final class ServerAgent implements Agent {
    // onStart: addSubscription(serverUri, stream)
    // doWork: subscription.poll(adapter, 10) + handler.onTimer() + tiến trình mở publication trả về
    // ConnectRequest: đóng publication cũ (nếu có), addExclusivePublication(uri, stream); chỉ gắn sink khi isConnected() (kiểm tra ở các duty cycle sau, không chặn)
}
```

Khi chưa có sink, hoặc `send` trả `false`, server ghi log warn và bỏ message. State của book không bị rollback, vì bid đã được chấp nhận theo thứ tự đến. Gateway sẽ thấy `TIMEOUT` cho request đó, còn snapshot lần sau vẫn đúng.

### auction-gateway

```java
public sealed interface FeCommand {
    record PlaceBid(String bidderId, String requestId, int lotId, long amount, String bidderName) implements FeCommand {}
    record GetSnapshot(String bidderId, String requestId) implements FeCommand {}
}
public final class FeCommandParser {   // Jackson tree model, kiểm tra chặt chẽ
    FeCommand parse(String bidderId, byte[] payload) throws ValidationException; // message chứa requestId nếu đọc được
}

public interface MqttPort {           // seam: FakeMqttPort trong test
    void publish(String topic, String json);   // QoS 1, không retain
}

public final class PendingRequests {  // chỉ agent thread dùng -> không cần đồng bộ
    long register(String bidderId, String requestId, long nowMs);   // trả correlation mới
    Optional<PendingRequest> complete(long correlation);
    List<PendingRequest> expire(long nowMs);                        // deadline = now + timeoutMs
    List<PendingRequest> drainAll();                                 // dùng khi mất kết nối server
}

public final class GatewayBridge implements ServerMessageListener {
    GatewayBridge(MqttPort mqtt, PendingRequests pending, RequestEncoder encoder, EpochClock clock);
    void onCommand(InboundCommand cmd, MessageSink serverSink, boolean serverReady);
    // InboundCommand = (bidderId, payload) từ MQTT; parse -> lỗi: publish ERROR INVALID_REQUEST
    // !serverReady hoặc send false -> publish ERROR SERVER_UNAVAILABLE (và xoá pending)
    void onBidAccepted(...); void onBidRejected(...); void onSnapshot(...);  // complete(corr) -> reply; không thấy corr -> log, bỏ qua
    void onLotUpdated(...); void onLotClosed(...);                            // publish auction/events
    int onTimer();               // expire -> ERROR TIMEOUT
    void onServerDisconnected(); // drainAll -> ERROR SERVER_UNAVAILABLE
}

public final class GatewayAgent implements Agent {
    // State: AWAITING_OUTBOUND_CONNECT -> SEND_CONNECT_REQUEST -> AWAITING_INBOUND_CONNECT -> READY
    // doWork:
    //   1. tiến state machine (không chặn)
    //   2. READY: subscription.poll(adapter, 10); nếu !publication.isConnected() || !subscription.isConnected()
    //      -> bridge.onServerDisconnected(), quay về AWAITING_OUTBOUND_CONNECT
    //   3. commandQueue.drain(cmd -> bridge.onCommand(cmd, sender, state==READY))
    //   4. bridge.onTimer()
}
```

**Mô hình thread của Gateway:** Paho gọi callback trên thread riêng. Callback chỉ `offer` `InboundCommand(bidderId, byte[])` vào `ManyToOneConcurrentArrayQueue` (dung lượng 4096) của Agrona. Nếu queue đầy, publish ngay `ERROR SERVER_BUSY` từ callback. Toàn bộ logic nằm trên agent thread nên `PendingRequests` không cần lock. `MqttAsyncClient.publish` thread-safe và không chặn, nên agent gọi trực tiếp được.

`PahoMqttPort` (req 5.1, 5.9):
- Dùng `MqttAsyncClient` với `setAutomaticReconnect(true)`, `cleanSession=true`.
- `MqttCallbackExtended.connectComplete(reconnect, uri)` luôn gọi `subscribe("auction/cmd/+", 1)`. Nhờ vậy lần kết nối lại sẽ subscribe lại.

`StaticFileServer`:
- Phục vụ `classpath:/web/**`; `/` trả về `index.html`.
- Content-type theo đuôi file.
- Đường dẫn chứa `..` bị chặn → 404.

### Topic & JSON (FE ↔ Gateway)

| Hướng | Topic | Payload |
|---|---|---|
| FE → GW | `auction/cmd/{bidderId}` | `{"type":"PLACE_BID","requestId":"r1","lotId":1,"amount":1200000,"bidderName":"An"}` hoặc `{"type":"GET_SNAPSHOT","requestId":"r2"}` |
| GW → FE (riêng) | `auction/reply/{bidderId}` | `{"type":"BID_ACCEPTED","requestId","lotId","amount","endsAt"}` · `{"type":"BID_REJECTED","requestId","lotId","reason":"BID_TOO_LOW","minNextBid"}` · `{"type":"SNAPSHOT","requestId","lots":[{lotId,name,currentPrice,minIncrement,minNextBid,leaderId,leaderName,endsAt,status,bidCount}],"serverTime"}` · `{"type":"ERROR","requestId"?, "code":"INVALID_REQUEST|TIMEOUT|SERVER_UNAVAILABLE|SERVER_BUSY","message"}` |
| GW → mọi FE | `auction/events` | `{"type":"LOT_UPDATED","lotId","currentPrice","minNextBid","leaderId","leaderName","endsAt","bidCount","extended"}` · `{"type":"LOT_CLOSED","lotId","winnerId"?, "winnerName"?, "amount"?}` |

Quy tắc validate `bidderId`: phải khớp `^[A-Za-z0-9_-]{1,64}$`, lấy từ phần cuối topic. `bidderName` được trim, độ dài 1..32 code point. `amount` phải là số JSON nguyên, nằm trong khoảng `long`. Số thực (`1.5`) hoặc chuỗi (`"100"`) đều bị coi là sai (req 5.6). `requestId` là chuỗi 1..64 ký tự.

`serverTime` có trong snapshot để FE bù lệch đồng hồ khi đếm ngược: `offset = serverTime - Date.now()`. Thời gian kết thúc lot dùng epoch ms của Server.

### FE

- `auction-state.js` là ES module thuần, chỉ có logic, không đụng DOM hay MQTT:
  - `applySnapshot(state, msg)`, `applyEvent(state, msg)` → state mới, kèm feed tối đa 50 dòng.
  - `suggestedBid(lot)`.
  - `remainingMs(lot, nowMs, offset)`.
  - `errorMessageVi(code|reason, extra)`.
  - `loadOrCreateIdentity(storage, promptFn, randomFn)`.
- `app.js`:
  - Gọi `mqtt.connect("ws://<host>:8083/mqtt", {reconnectPeriod: 1000})`.
  - Ở sự kiện `connect`: subscribe 2 topic, rồi gửi `GET_SNAPSHOT`. Sự kiện này chạy cả khi kết nối lần đầu lẫn khi kết nối lại (req 6.7).
  - Sự kiện `offline`/`close` → hiện badge "Mất kết nối".
  - Render bằng DOM API, đếm ngược bằng `setInterval(250ms)`.
- URL broker lấy từ `window.location.hostname` và cổng 8083, có thể đổi bằng query `?broker=`.

### Cấu hình (req 1.5)

| Key (env / -D) | Mặc định |
|---|---|
| `AUCTION_SERVER_URI` | `aeron:udp?endpoint=localhost:2000` |
| `AUCTION_GATEWAY_URI` | `aeron:udp?endpoint=localhost:2001` |
| `AUCTION_STREAM_ID` | `1001` |
| `AUCTION_LOTS` | 3 lot mẫu, thời lượng 300/420/600 giây |
| `AUCTION_ANTI_SNIPING_MS` | `10000` |
| `AUCTION_MQTT_URL` | `tcp://localhost:1883` |
| `AUCTION_REQUEST_TIMEOUT_MS` | `2000` |
| `AUCTION_HTTP_PORT` | `8080` |
| `AUCTION_AERON_DIR` | mặc định của Aeron + `-server` / `-gateway` |

System property (`-Dauction.server.uri`) ưu tiên hơn env. `*Config.from(Map<String,String> env, Properties props)` là pure function nên test được.

## Data Models

### SBE schema (`auction-schema.xml`, `id=1`, `version=0`, `package=com.example.auction.protocol.sbe`, little endian)

Types:
- `messageHeader` (chuẩn).
- `groupSizeEncoding`.
- `varStringEncoding` (`uint32` length, `uint8` data, `characterEncoding="UTF-8"`).
- `enum LotStatus : uint8 {OPEN=0, CLOSED=1}`.
- `enum RejectReason : uint8 {INVALID_AMOUNT=1, UNKNOWN_LOT=2, LOT_CLOSED=3, ALREADY_LEADING=4, BID_TOO_LOW=5}`.
- `enum BooleanType : uint8 {F=0, T=1}`.

| id | Message | Fixed fields | Var data / group |
|---|---|---|---|
| 1 | `ConnectRequest` | `returnConnectStream int32` | `returnConnectUri` |
| 2 | `PlaceBidRequest` | `correlationId int64, lotId int32, amount int64` | `bidderId`, `bidderName` |
| 3 | `BidAccepted` | `correlationId int64, lotId int32, amount int64, endsAtMs int64` | – |
| 4 | `BidRejected` | `correlationId int64, lotId int32, reason RejectReason, minNextBid int64` | – |
| 5 | `SnapshotRequest` | `correlationId int64` | – |
| 6 | `LotSnapshot` | `correlationId int64, serverTimeMs int64` | group `lots {lotId int32, startingPrice int64, currentPrice int64, minIncrement int64, endsAtMs int64, status LotStatus, bidCount int32; data name, leaderId, leaderName}` |
| 7 | `LotUpdated` | `lotId int32, currentPrice int64, minNextBid int64, endsAtMs int64, bidCount int32, extended BooleanType` | `leaderId`, `leaderName` |
| 8 | `LotClosed` | `lotId int32, winningAmount int64` | `winnerId`, `winnerName` (rỗng = không có người thắng) |

Quy tắc SBE:
- Field cố định đứng trước, group đứng trước var data.
- Phải đọc var data đúng thứ tự khai báo. Các decoder trong handler tuân theo quy tắc này.
- `LotSnapshot` với 3 đến vài chục lot vẫn nhỏ hơn MTU mặc định nhiều (Aeron tự phân mảnh khi lớn hơn, `FragmentAssembler` ghép lại). Vì vậy cả hai phía đều bọc adapter bằng `FragmentAssembler`.

Bên nhận kiểm tra `headerDecoder.schemaId() == MessageHeaderDecoder.SCHEMA_ID`. Nếu khác, hoặc `templateId` không biết, thì log warn và return (req 2.4).

## Error Handling

| Tình huống | Xử lý |
|---|---|
| JSON hỏng hoặc sai field | `ERROR INVALID_REQUEST`, kèm `requestId` nếu đọc được; không gửi tới Server |
| Queue lệnh đầy | `ERROR SERVER_BUSY` (từ thread Paho) |
| Gateway chưa READY, hoặc `send` false | `ERROR SERVER_UNAVAILABLE`, xoá pending |
| Quá thời gian timeout | `ERROR TIMEOUT`, xoá pending |
| Response có correlation lạ hoặc trễ | log warn, bỏ qua |
| Server mất publication tới gateway | log warn, bỏ response/event; đợi `ConnectRequest` mới |
| Gateway phát hiện mất kết nối | toàn bộ pending → `SERVER_UNAVAILABLE`; quay lại state kết nối |
| Mất kết nối EMQX | Paho tự kết nối lại, `connectComplete` subscribe lại; publish lúc offline thì log và bỏ (Paho ném `MqttException`, được bắt lại) |
| Exception trong `doWork` | `AgentRunner` errorHandler log; agent vẫn chạy |
| SIGINT/SIGTERM | `ShutdownSignalBarrier` → đóng theo thứ tự: AgentRunner → HTTP/MQTT → Aeron → MediaDriver |

## Testability

| Seam | Mục đích |
|---|---|
| `EpochClock` (Agrona). Test dùng `CachedEpochClock` | Điều khiển thời gian khi test anti-sniping, đóng lot, timeout |
| `AuctionBook` thuần, nhận `nowMs` làm tham số | Unit test toàn bộ luật đấu giá, không cần Aeron |
| `MessageSink` + `CapturingSink` (copy bytes ra list) | Test `ServerMessageHandler` và `GatewayBridge` bằng codec SBE thật, không cần media driver |
| `MqttPort` + `FakeMqttPort` (ghi lại `(topic, json)`) | Test `GatewayBridge` không cần broker |
| `ServerMessageListener` | `GatewayAdapter` decode SBE → listener, test bằng listener ghi lại |
| `*Config.from(env, props)` | Test cấu hình không cần đụng biến môi trường thật |
| `ServerRuntime` / `GatewayRuntime` (`AutoCloseable`, `start(config)`) | `main` chỉ gọi `start` + `barrier.await()` + `close()`, nên IT dùng được runtime y như khi chạy thật |
| `auction-state.js` thuần | `node --test`, không cần browser |

Test được đặt ở các mức:

| Ranh giới | Mức | Cách |
|---|---|---|
| Codec SBE | unit | Round-trip với buffer `UnsafeBuffer` |
| Luật đấu giá, parser, JSON, pending | unit | JUnit thuần |
| Server handler, gateway bridge | unit | Codec thật + fake sink/port |
| Aeron RPC thật (ConnectRequest, poll, reconnect) | integration (`*IT`, Failsafe) | Embedded MediaDriver dùng chung, UDP localhost với port trống, `ServerAgent` + `GatewayAgent` trên `AgentRunner`, `FakeMqttPort` |
| Paho ↔ EMQX (subscribe, publish, tự subscribe lại) | integration (`*IT`) | Testcontainers `emqx/emqx:5.10.x`; kick client qua REST API `DELETE /api/v5/clients/{id}` để mô phỏng rớt kết nối |
| Luồng đầy đủ: 2 "FE" (Paho test client) → EMQX → Gateway → Server → broadcast | e2e (`*IT`) | Testcontainers EMQX + server/gateway chạy trong process |
| UI trong browser | thủ công | Checklist trong README (xem test plan, phần "Not automated") |

Test cần Docker được đánh dấu `@Testcontainers(disabledWithoutDocker = true)`. Máy dev có Docker nên mặc định chúng chạy.

## Correctness Properties

- **P-1:** Với mọi chuỗi bid đã cho một lot đang OPEN, `currentPrice` sau mỗi bid được chấp nhận tăng ngặt và luôn ≥ `startingPrice`. Mỗi bid được chấp nhận ≥ `minNextBid` tại thời điểm xét. Validates: 4.2, 4.3, 4.8
- **P-2:** Mọi bid bị từ chối không làm thay đổi `LotView` của bất kỳ lot nào. Validates: 4.3, 4.4, 4.5, 4.6, 4.7
- **P-3:** Mỗi lot được đóng đúng một lần. Gọi `closeExpired` nhiều lần với thời gian tăng dần chỉ trả về lot đó một lần, và sau khi đóng mọi bid đều bị `LOT_CLOSED`. Validates: 4.5, 4.10
- **P-4:** Với mọi message hợp lệ, encode rồi decode trả về giá trị bằng nhau (kể cả chuỗi Unicode). Validates: 2.2
- **P-5:** Mỗi request mà Gateway đã nhận, nếu hợp lệ về cú pháp, thì nhận đúng **một** reply trên `auction/reply/{bidderId}`: kết quả, `TIMEOUT` hoặc `SERVER_UNAVAILABLE`. Không có reply thứ hai, kể cả khi response đến muộn. Validates: 3.4, 5.3, 5.7, 5.8, 3.7
- **P-6:** `endsAtMs` của một lot không bao giờ giảm. Validates: 4.9

## Requirement coverage

| Req | Thành phần |
|---|---|
| 1.1–1.5 | parent `pom.xml`, Maven wrapper, `auction-protocol` + exec/build-helper, shade plugin, `*Config` |
| 2.1–2.4 | `auction-schema.xml`, dispatch theo templateId trong `ServerMessageHandler`/`GatewayAdapter` |
| 3.1, 3.7 | `GatewayAgent` state machine |
| 3.2, 3.3 | `ServerAgent` + `ServerMessageHandler` |
| 3.4 | `PendingRequests` + correlation trong response |
| 3.5 | `AeronSender` + `GatewayBridge` |
| 3.6 | `ServerMain` / `GatewayMain` + `ShutdownSignalBarrier` |
| 4.1–4.12 | `LotSpecParser`, `AuctionBook`, `ServerMessageHandler.onTimer`, `ServerAgent` |
| 5.1, 5.9 | `PahoMqttPort` |
| 5.2–5.8 | `FeCommandParser`, `GatewayBridge`, `PendingRequests`, `ReplyJson` |
| 6.1–6.8 | `frontend/` |
| 7.1 | `docker-compose.yml` |
| 7.2 | e2e IT |
| 7.3 | `StaticFileServer` |
