# Design Document: Đăng lot mới (create-lot)

## Overview

Thêm một RPC mới `CREATE_LOT` đi cùng đường với `PLACE_BID`:

```
FE --CREATE_LOT (JSON)--> auction/cmd/{bidderId} --> Gateway --CreateLotRequest (SBE)--> Server
FE <--LOT_CREATED / LOT_REJECTED-- auction/reply/{bidderId} <-- Gateway <--LotCreated / LotRejected-- Server
mọi FE <--LOT_OPENED-- auction/events <-- Gateway <--LotOpened-- Server
```

Server vẫn là nguồn sự thật duy nhất: cấp `lotId`, kiểm tra giới hạn, mở lot trên agent thread. Gateway kiểm tra input sớm để request rác không tới Server (giống `PLACE_BID`), nhưng Server kiểm tra lại vì nó không tin bất kỳ ai gửi SBE tới (req 2.4).

Quyết định chính:
- **Lot mới dùng chung `Lot`/`AuctionBook`** với lot cấu hình: chỉ thêm seller vào `LotSpec`. Nhờ vậy bid, anti-sniping, đóng lot và snapshot áp dụng nguyên vẹn (req 2.6) mà không nhân đôi logic.
- **Giới hạn input nằm ở `auction-protocol` (`LotLimits`)**: Gateway và Server không phụ thuộc nhau nhưng cùng phụ thuộc `auction-protocol`, nên một chỗ định nghĩa đảm bảo hai bên không lệch nhau. FE (không có build step) chép lại các hằng số trong `auction-state.js`.
- **Reply và event là hai message riêng** (`LotCreated` cho seller, `LotOpened` cho mọi người), cùng mô hình `BidAccepted` + `LotUpdated` hiện có.

## Architecture

```mermaid
sequenceDiagram
    participant FE as FE (seller)
    participant O as FE (người xem)
    participant E as EMQX
    participant G as Gateway agent
    participant S as Server agent
    FE->>E: auction/cmd/{id} CREATE_LOT
    E->>G: (Paho → queue)
    G->>G: FeCommandParser + LotLimits
    G->>S: CreateLotRequest(correlationId, ...)
    S->>S: AuctionBook.createLot(now)
    S-->>G: LotCreated(correlationId, lotId, endsAt)
    S-->>G: LotOpened(lot)
    G-->>E: auction/reply/{id} LOT_CREATED
    G-->>E: auction/events LOT_OPENED
    E-->>FE: LOT_CREATED, LOT_OPENED
    E-->>O: LOT_OPENED
```

Không có thread hay component mới; mọi thay đổi nằm trong các class sẵn có.

## Components and Interfaces

### auction-protocol

- `auction-schema.xml`: thêm message và field (xem Data Models).
- `LotLimits` (mới, `com.example.auction.protocol`):
  ```java
  public final class LotLimits {
      public static final int MAX_NAME_CODE_POINTS = 64;
      public static final long MAX_PRICE = 1_000_000_000_000_000L;   // 10^15 VND
      public static final long MIN_DURATION_SECONDS = 10;
      public static final long MAX_DURATION_SECONDS = 86_400;
      public static boolean isValidName(String name);                 // sau strip, 1..64 code point
      public static boolean isValidPrice(long value);                 // 1..MAX_PRICE
      public static boolean isValidDurationSeconds(long seconds);
  }
  ```

### auction-server

- `LotSpec` thêm `sellerId`, `sellerName` (constructor 5 tham số cũ giữ lại, seller = `""`), để `LotSpecParser` và test cũ không đổi.
- `LotView` thêm `sellerId`, `sellerName`; thêm `hasSeller()`.
- `RejectReason` thêm `OWN_LOT`. Thứ tự kiểm tra trong `placeBid`: `INVALID_AMOUNT`, `UNKNOWN_LOT`, `LOT_CLOSED`, **`OWN_LOT`**, `ALREADY_LEADING`, `BID_TOO_LOW`.
- `LotRejectReason` (enum domain mới): `INVALID_LOT`, `TOO_MANY_LOTS`.
- `CreateOutcome` (sealed, mới): `Created(LotView lot)`, `Rejected(LotRejectReason reason)`.
- `AuctionBook`:
  ```java
  public AuctionBook(List<LotSpec> specs, long startEpochMs, long antiSnipingMs, int maxOpenLots)
  public CreateOutcome createLot(String name, long startingPrice, long minIncrement, long durationMs,
                                 String sellerId, String sellerName, long nowMs)
  ```
  - Constructor cũ 3 tham số giữ lại với `maxOpenLots = Integer.MAX_VALUE` cho test hiện có.
  - `nextLotId` = max(id cấu hình) + 1, tăng sau mỗi lần tạo thành công; không bao giờ giảm (req 2.2). Nếu vượt `Integer.MAX_VALUE` thì từ chối `TOO_MANY_LOTS` (không thể cấp id mới).
  - Số lot đang mở = số lot có `isOpenAt(nowMs)`; lot đã hết giờ nhưng timer chưa đóng không tính (req 2.5).
  - Kiểm tra theo thứ tự: `INVALID_LOT` (dùng `LotLimits`, `durationMs` phải chia hết cho 1000 và nằm trong khoảng giây), rồi `TOO_MANY_LOTS`.
  - `endsAtMs = nowMs + durationMs`.
- `ServerMessageHandler`: case `CreateLotRequestDecoder.TEMPLATE_ID` → `book.createLot(..., clock.time())`; `Created` → gửi `LotCreated` rồi `LotOpened`; `Rejected` → chỉ gửi `LotRejected`. Snapshot ghi thêm `sellerId`, `sellerName`. `OWN_LOT` đi qua `RejectReason.valueOf(name)` sẵn có.
- `ServerConfig` thêm `maxOpenLots` từ `AUCTION_MAX_OPEN_LOTS` (mặc định 50, phải > 0); `ServerRuntime` truyền vào `AuctionBook`.

### auction-gateway

- `FeCommand.CreateLot(bidderId, requestId, name, startingPrice, minIncrement, durationSeconds, sellerName)`.
- `FeCommandParser`: case `"CREATE_LOT"`; dùng `requiredLong` sẵn có + `LotLimits`; `name` strip; `sellerName` dùng cùng hàm kiểm tra với `bidderName` (tách thành `displayName(root, field, requestId)`).
- `RequestEncoder.createLot(correlationId, cmd)`: `durationMs = durationSeconds * 1000`.
- `LotState` thêm `sellerId`, `sellerName` (snapshot và `LOT_OPENED` dùng chung record này).
- `ServerMessageListener` thêm:
  ```java
  void onLotCreated(long correlationId, int lotId, long endsAtMs);
  void onLotRejected(long correlationId, String reason);
  void onLotOpened(LotState lot);
  ```
- `GatewayAdapter`: decode 3 message mới; `LotOpened` → `LotState` với `currentPrice = startingPrice`, `minNextBid = startingPrice`, `status = "OPEN"`, `bidCount = 0`, leader rỗng.
- `ReplyJson`: `lotCreated`, `lotRejected`, `lotOpened`; tách `writeLot(ObjectNode, LotState)` dùng chung cho snapshot và `lotOpened` để field luôn giống nhau (req 3.1).
- `GatewayBridge`: switch thêm `CreateLot`; `onLotCreated`/`onLotRejected` → reply topic qua `PendingRequests` (nên `TIMEOUT`, `SERVER_UNAVAILABLE`, correlation lạ tự có, req 1.8); `onLotOpened` → `auction/events`.

### Topic & JSON

| Hướng | Topic | Payload |
|---|---|---|
| FE → GW | `auction/cmd/{bidderId}` | `{"type":"CREATE_LOT","requestId","name","startingPrice","minIncrement","durationSeconds","sellerName"}` |
| GW → FE | `auction/reply/{bidderId}` | `{"type":"LOT_CREATED","requestId","lotId","endsAt"}` |
| GW → FE | `auction/reply/{bidderId}` | `{"type":"LOT_REJECTED","requestId","reason"}` (`INVALID_LOT` \| `TOO_MANY_LOTS`) |
| GW → mọi FE | `auction/events` | `{"type":"LOT_OPENED","lotId","name","startingPrice","currentPrice","minIncrement","minNextBid","leaderId":"","leaderName":"","endsAt","status":"OPEN","bidCount":0,"sellerId","sellerName"}` |
| GW → FE | `auction/reply/{bidderId}` | `SNAPSHOT`: mỗi lot thêm `sellerId`, `sellerName` (rỗng với lot cấu hình) |
| GW → FE | `auction/reply/{bidderId}` | `BID_REJECTED` có thể mang `reason: "OWN_LOT"` |

### FE

`js/auction-state.js` (thuần, test bằng `node --test`):
- `LOT_LIMITS` (chép từ `LotLimits`) và `DURATION_PRESETS = [60, 300, 600, 1800, 3600]` giây.
- `defaultNewLot()` → `{name: '', startingPrice: 1000000, minIncrement: 50000, durationSeconds: 300}`.
- `validateNewLot(form)` → `{}` khi hợp lệ, hoặc `{field: message}` cho từng field sai.
- `createLotCommand(form, identity)` → payload `CREATE_LOT` (không có `requestId`, `send()` thêm vào).
- `applyEvent` thêm `LOT_OPENED`: nếu `lotId` đã có thì trả nguyên `state` (cùng tham chiếu); ngược lại thêm vào `lots`, nối vào cuối `order`, thêm feed `{kind: 'opened', text: '<seller> listed "<name>" at <price>'}`.
- `isOwnLot(lot, bidderId)` → `lot.sellerId !== '' && lot.sellerId === bidderId`.
- `createReplyOutcome(msg, pendingRequestId)` → `'created'` (LOT_CREATED), `'failed'` (LOT_REJECTED hoặc ERROR cùng requestId), `null` (không liên quan).
- `errorMessage` thêm `INVALID_LOT`, `TOO_MANY_LOTS`, `OWN_LOT` (tiếng Anh, theo UI hiện tại).

`index.html` + `js/app.js` (chỉ wiring): nút "New lot" ở header mở `<dialog id="new-lot">` với form (tên, giá khởi điểm, bước giá, `<select>` thời lượng từ `DURATION_PRESETS`). Submit: `validateNewLot` → hiện lỗi cạnh field; hợp lệ thì `send(createLotCommand(...))`, lưu `pendingCreateId`, khoá nút. `onReply` hỏi `createReplyOutcome`: `created` → đóng dialog, toast, `selectedId = msg.lotId` (lot có thể tới qua `LOT_OPENED` trước hoặc sau reply; render bỏ qua lot chưa có); `failed` → mở khoá nút, giữ dữ liệu, hiện `errorMessage`. Bảng đặt giá: nếu `isOwnLot` thì note "Your lot", disable nút bid.

## Data Models

### SBE schema (`version` 0 → 1)

Field mới trong message cũ có `sinceVersion="1"`. Gateway và Server luôn deploy cùng phiên bản (cùng commit, cùng Helm release), nên không hỗ trợ trộn version cũ và mới; tăng version chỉ để ghi lại thay đổi.

```xml
<enum name="RejectReason"> ... <validValue name="OWN_LOT">6</validValue></enum>
<enum name="LotRejectReason" encodingType="uint8">
    <validValue name="INVALID_LOT">1</validValue>
    <validValue name="TOO_MANY_LOTS">2</validValue>
</enum>

<!-- LotSnapshot.lots: thêm sau leaderName -->
<data name="sellerId" id="14" type="varStringEncoding" sinceVersion="1"/>
<data name="sellerName" id="15" type="varStringEncoding" sinceVersion="1"/>

<sbe:message name="CreateLotRequest" id="9">
    <field name="correlationId" id="1" type="int64"/>
    <field name="startingPrice" id="2" type="int64"/>
    <field name="minIncrement" id="3" type="int64"/>
    <field name="durationMs" id="4" type="int64"/>
    <data name="sellerId" id="5" type="varStringEncoding"/>
    <data name="sellerName" id="6" type="varStringEncoding"/>
    <data name="name" id="7" type="varStringEncoding"/>
</sbe:message>
<sbe:message name="LotCreated" id="10">
    <field name="correlationId" id="1" type="int64"/>
    <field name="lotId" id="2" type="int32"/>
    <field name="endsAtMs" id="3" type="int64"/>
</sbe:message>
<sbe:message name="LotRejected" id="11">
    <field name="correlationId" id="1" type="int64"/>
    <field name="reason" id="2" type="LotRejectReason"/>
</sbe:message>
<sbe:message name="LotOpened" id="12">
    <field name="lotId" id="1" type="int32"/>
    <field name="startingPrice" id="2" type="int64"/>
    <field name="minIncrement" id="3" type="int64"/>
    <field name="endsAtMs" id="4" type="int64"/>
    <data name="name" id="5" type="varStringEncoding"/>
    <data name="sellerId" id="6" type="varStringEncoding"/>
    <data name="sellerName" id="7" type="varStringEncoding"/>
</sbe:message>
```

Kích thước: với 50 lot đang mở cộng lot đã đóng, snapshot vẫn vài KB; giới hạn message của Aeron với `term-length=1m` là 128 KiB. Lot CLOSED không bị dọn (ngoài phạm vi), nên một Server chạy rất lâu với hàng nghìn lot sẽ tiến gần giới hạn đó; ghi nhận rủi ro này, chưa xử lý.

### Cấu hình

| Env | Property | Mặc định | Ý nghĩa |
|---|---|---|---|
| `AUCTION_MAX_OPEN_LOTS` | `auction.max.open.lots` | `50` | Số lot OPEN tối đa cùng lúc khi tạo lot mới (req 2.5, 5.3) |

## Error Handling

| Tình huống | Xử lý |
|---|---|
| JSON `CREATE_LOT` sai field/kiểu/giới hạn | Gateway: `ERROR INVALID_REQUEST` kèm `requestId`, không gửi Server (req 1.2–1.5) |
| Server chưa kết nối, `offer` thất bại | `ERROR SERVER_UNAVAILABLE` (luồng chung, req 1.8) |
| Server không trả lời trong timeout | `ERROR TIMEOUT`; reply muộn bị bỏ qua (req 1.8) |
| Request SBE không hợp lệ tới thẳng Server | `LotRejected INVALID_LOT`, không tạo lot (req 2.4) |
| Đủ số lot đang mở, hoặc hết id | `LotRejected TOO_MANY_LOTS` (req 2.5) |
| Seller bid vào lot của mình | `BidRejected OWN_LOT` (req 2.7) |
| `LotRejectReason` không biết (`NULL_VAL`) ở Gateway | Gửi `reason: "UNKNOWN"`; FE hiện thông báo chung |
| FE nhận `LOT_OPENED` trùng | Bỏ qua (req 3.3) |
| FE nhận `LOT_CREATED` trước `LOT_OPENED` | Chọn `lotId`; render chờ tới khi lot có trong state |

## Testability

| Seam | Cách test | Mức |
|---|---|---|
| `AuctionBook.createLot(..., nowMs)` | Thời gian truyền vào; không I/O | unit + property (seeded `@ParameterizedTest`, như `AuctionBookPropertyTest`) |
| `ServerMessageHandler` | `EpochClock` inject + `MessageSink` thu message vào list, decode bằng codec SBE thật | unit |
| `LotLimits`, `FeCommandParser` | Hàm thuần | unit |
| `GatewayBridge` | `MqttPort` fake + `MessageSink` fake + `EpochClock` thủ công (như `GatewayBridgeTest`) | unit |
| `GatewayAdapter`, `ReplyJson` | Encode SBE thật → decode; so JSON | unit |
| Codec | Round-trip trong `CodecRoundTripTest` | unit |
| `ServerConfig` | `from(Map, Properties)` | unit |
| FE logic | Hàm thuần trong `auction-state.js`, `node --test` | unit |
| Toàn luồng | `AuctionE2EIT`: Server + Gateway thật + EMQX Testcontainers + client MQTT Paho | e2e |
| `app.js`/`index.html` | Không có harness DOM trong repo; giữ logic ở `auction-state.js` để phần không test được chỉ là wiring | thủ công |

## Correctness Properties

- **P-1**: Với mọi chuỗi thao tác tạo/bid/đóng, các `lotId` được cấp đôi một khác nhau, tăng nghiêm ngặt và lớn hơn mọi id cấu hình. Validates: 2.2
- **P-2**: Mọi `createLot` bị từ chối để `snapshot()` không đổi (trước = sau). Validates: 2.4, 2.5
- **P-3**: Sau mỗi `createLot` thành công tại `nowMs`, số lot `OPEN` chưa hết giờ ≤ `maxOpenLots`. Validates: 2.5
- **P-4**: Với mọi chuỗi bid, không lot nào có `leaderId` = `sellerId` của nó. Validates: 2.7
- **P-5**: Mọi lot (cấu hình hoặc tạo mới) được `closeExpired` trả về đúng một lần, và chỉ sau `endsAtMs`. Validates: 2.6
- **P-6** (FE): `applyEvent` với `LOT_OPENED` có tính idempotent: áp dụng hai lần cho kết quả như một lần. Validates: 3.2, 3.3

## Requirement coverage

| Req | Thiết kế |
|---|---|
| 1.1–1.5 | `FeCommandParser` + `LotLimits`, `RequestEncoder.createLot` |
| 1.6–1.8 | `GatewayBridge` + `PendingRequests` + `ReplyJson` |
| 2.1–2.5 | `AuctionBook.createLot`, `ServerMessageHandler` |
| 2.6 | `Lot` dùng chung, P-5 |
| 2.7 | `RejectReason.OWN_LOT`, P-4 |
| 2.8 | Snapshot thêm seller |
| 3.1 | `LotOpened` → `ReplyJson.lotOpened` |
| 3.2–3.3 | `applyEvent` LOT_OPENED, P-6 |
| 4.1–4.6 | `auction-state.js` + dialog trong `app.js` |
| 5.1–5.3 | Full suite, `AuctionE2EIT`, `ServerConfig.maxOpenLots` |
