# Requirements Document

## Introduction

Port ví dụ RPC trong `aeron-cookbook-code` (`aeron-core/.../aeron/rpc`, Gradle) sang một project **Maven multi-module** có cấu trúc chuẩn, giữ mô hình RPC gốc của Aeron (client gửi `ConnectRequest` kèm URI để server mở kênh trả về, rồi gửi request và nhận response theo `correlation`), dùng **SBE** cho mọi message trên Aeron.

Bản gốc chỉ gửi 1 chuỗi, server trả về chuỗi viết hoa rồi tắt. Bản này mở rộng thành một hệ thống chạy liên tục, với usecase **Đấu giá trực tuyến realtime (Live Auction)**:

```
Browser (FE) --MQTT/WebSocket--> EMQX --MQTT--> Gateway ("client" Aeron) --Aeron UDP + SBE--> Auction Server
Browser (FE) <--WS broadcast---- EMQX <--MQTT-- Gateway <--Aeron UDP + SBE-- Auction Server
```

Lý do chọn đấu giá: server là **nguồn sự thật duy nhất, chạy single-thread** (đúng kiểu Aeron agent), nên thứ tự bid được xác định rõ ràng, không cần lock. Mỗi bid là một RPC cần trả lời riêng cho người gửi (chấp nhận / từ chối và lý do), còn bid được chấp nhận phải **broadcast** cho mọi người xem. Ngoài ra có logic theo thời gian (đếm ngược, chống bid phút chót), nên luồng FE → client → server → client → broadcast có ý nghĩa thật.

Các usecase khác cũng hợp kiến trúc này (để so sánh): bình chọn live trong buổi thuyết trình, canvas pixel cộng tác, sổ lệnh (order book) mini, flash sale giới hạn số lượng. Ta chọn đấu giá vì nó có đủ: RPC có lỗi nghiệp vụ, broadcast, state cần snapshot khi mới vào, và timer.

## Glossary

- **Server**: process Aeron chạy engine đấu giá; giữ toàn bộ state; port từ `ServerAgent`/`ServerAdapter`.
- **Gateway**: process Aeron client (port từ `ClientAgent`/`ClientAdapter`), làm cầu nối MQTT ↔ Aeron. Đây là "client" trong sơ đồ của người dùng.
- **FE**: trang web tĩnh trong browser, kết nối tới EMQX bằng MQTT over WebSocket.
- **Lot**: một món hàng đang đấu giá, có `lotId`, tên, giá khởi điểm, bước giá tối thiểu, thời điểm kết thúc.
- **Bidder**: người dùng FE, định danh bằng `bidderId` (FE tự sinh và lưu trong localStorage) và tên hiển thị.
- **Correlation**: id do Gateway sinh cho mỗi request, dùng để ghép response với request.
- **Anti-sniping**: bid được chấp nhận trong N giây cuối thì thời gian kết thúc lot được gia hạn thêm N giây.

## Requirements

### Requirement 1: Cấu trúc project Maven

**User Story:** Là developer, tôi muốn project Maven multi-module chuẩn, để build, test và chạy từng thành phần độc lập bằng một lệnh.

#### Acceptance Criteria
1. WHEN chạy `./mvnw verify` ở thư mục gốc THEN build SHALL compile và chạy test thành công cho mọi module, không cần cài gì ngoài JDK 25+ (Maven Wrapper có sẵn).
2. THE project SHALL gồm các module tách biệt: `auction-protocol` (SBE schema + codec sinh ra), `auction-server`, `auction-gateway`, và FE tĩnh; `auction-server` và `auction-gateway` không phụ thuộc lẫn nhau, chỉ phụ thuộc `auction-protocol`.
3. WHEN build module `auction-protocol` THEN codec SBE SHALL được sinh từ file schema XML trong lúc build; không commit code sinh ra vào `src/`.
4. WHEN chạy `./mvnw package` THEN `auction-server` và `auction-gateway` SHALL mỗi cái tạo ra một jar chạy được bằng `java -jar`.
5. THE cấu hình runtime (URI/stream Aeron, URL MQTT, danh sách lot, thời gian anti-sniping) SHALL đọc từ biến môi trường hoặc system property, có giá trị mặc định chạy được trên localhost.

### Requirement 2: Giao thức SBE

**User Story:** Là developer, tôi muốn mọi message giữa Gateway và Server được mã hoá bằng SBE với schema có version, để nhanh, không tạo rác và đổi schema được an toàn.

#### Acceptance Criteria
1. THE schema SHALL định nghĩa ít nhất: `ConnectRequest` (stream + URI trả về, như bản gốc), `PlaceBidRequest`, `BidAccepted`, `BidRejected` (kèm mã lý do), `SnapshotRequest`, `LotSnapshot`, `LotUpdated`, `LotClosed`.
2. WHEN một message bất kỳ được encode rồi decode THEN mọi field SHALL giữ nguyên giá trị (round-trip), kể cả chuỗi Unicode tiếng Việt trong tên bidder/lot.
3. THE số tiền SHALL được biểu diễn bằng số nguyên (đơn vị nhỏ nhất, ví dụ VND) kiểu `int64`, không dùng số thực.
4. IF nhận được message có `templateId` không biết hoặc `schemaId` khác THEN bên nhận SHALL bỏ qua message đó, ghi log cảnh báo và tiếp tục xử lý message sau.

### Requirement 3: Kết nối RPC Aeron (giữ mô hình bản gốc)

**User Story:** Là developer, tôi muốn giữ cơ chế RPC của bản gốc nhưng chạy liên tục, để server phục vụ request mãi chứ không tắt sau một lần.

#### Acceptance Criteria
1. WHEN Gateway khởi động THEN nó SHALL mở publication tới Server, chờ kết nối, gửi `ConnectRequest` với URI/stream trả về của mình, và chỉ chuyển sang trạng thái READY khi subscription trả về đã connected.
2. WHEN Server nhận `ConnectRequest` THEN nó SHALL mở publication tới URI/stream trong request và dùng nó cho mọi response và event sau đó.
3. WHEN Server đã trả lời một request THEN nó SHALL tiếp tục chạy và xử lý request tiếp theo (khác bản gốc: không tắt sau response đầu tiên).
4. WHEN Gateway gửi một request kèm correlation THEN response tương ứng SHALL mang đúng correlation đó.
5. IF `offer` trả về back-pressure hoặc admin action THEN bên gửi SHALL thử lại có giới hạn; IF vẫn thất bại THEN SHALL ghi log lỗi, không treo agent thread và (ở Gateway) trả lỗi `SERVER_UNAVAILABLE` cho FE.
6. WHEN nhận SIGINT/SIGTERM THEN mỗi process SHALL đóng publication, subscription, Aeron và media driver nhúng rồi thoát.
7. IF Gateway mất kết nối với Server (publication không còn connected) THEN Gateway SHALL trả `SERVER_UNAVAILABLE` cho mọi request mới và tự thực hiện lại quy trình kết nối ở 3.1.

### Requirement 4: Engine đấu giá (Server)

**User Story:** Là bidder, tôi muốn hệ thống xét bid công bằng theo thứ tự đến, để người trả giá cao nhất hợp lệ thắng.

#### Acceptance Criteria
1. WHEN Server khởi động THEN nó SHALL nạp danh sách lot từ cấu hình, mỗi lot ở trạng thái OPEN với giá hiện tại = giá khởi điểm và chưa có người dẫn đầu.
2. WHEN nhận bid cho lot OPEN với số tiền ≥ giá khởi điểm (nếu chưa có bid) hoặc ≥ giá hiện tại + bước giá (nếu đã có bid) THEN Server SHALL chấp nhận: cập nhật giá hiện tại và người dẫn đầu, trả `BidAccepted` và phát event `LotUpdated`.
3. IF số tiền thấp hơn mức tối thiểu ở 4.2 THEN Server SHALL trả `BidRejected` với lý do `BID_TOO_LOW` kèm mức tối thiểu hiện tại, và state lot không đổi.
4. IF `lotId` không tồn tại THEN Server SHALL trả `BidRejected` với lý do `UNKNOWN_LOT`.
5. IF lot đã CLOSED THEN Server SHALL trả `BidRejected` với lý do `LOT_CLOSED`.
6. IF bidder đang dẫn đầu lot đó gửi bid tiếp THEN Server SHALL trả `BidRejected` với lý do `ALREADY_LEADING`.
7. IF số tiền ≤ 0 THEN Server SHALL trả `BidRejected` với lý do `INVALID_AMOUNT`.
8. WHEN hai bid cùng số tiền cho cùng lot đến lần lượt THEN Server SHALL chấp nhận bid đến trước và từ chối bid sau với `BID_TOO_LOW`.
9. WHEN một bid được chấp nhận khi thời gian còn lại của lot ≤ cửa sổ anti-sniping THEN Server SHALL dời thời điểm kết thúc thành (thời điểm bid + cửa sổ anti-sniping), và `LotUpdated` SHALL mang thời điểm kết thúc mới.
10. WHEN đồng hồ của Server vượt qua thời điểm kết thúc của một lot OPEN THEN Server SHALL chuyển lot sang CLOSED và phát `LotClosed` kèm người thắng và giá thắng (hoặc "không có người thắng" nếu chưa ai bid), đúng một lần cho mỗi lot.
11. WHEN nhận `SnapshotRequest` THEN Server SHALL trả `LotSnapshot` chứa trạng thái hiện tại của mọi lot (id, tên, giá hiện tại, bước giá, người dẫn đầu, thời điểm kết thúc, trạng thái).
12. THE Server SHALL xử lý mọi request và timer trên một agent thread duy nhất; thời gian lấy từ một clock được inject.

### Requirement 5: Gateway – cầu nối MQTT ↔ Aeron

**User Story:** Là FE, tôi muốn nói chuyện với hệ thống chỉ qua MQTT (JSON), để browser không phải biết gì về Aeron hay SBE.

#### Acceptance Criteria
1. WHEN Gateway khởi động THEN nó SHALL kết nối tới EMQX và subscribe `auction/cmd/+` (topic lệnh từ FE, phần cuối là `bidderId`).
2. WHEN nhận JSON hợp lệ `{"type":"PLACE_BID","requestId":..,"lotId":..,"amount":..,"bidderName":..}` trên `auction/cmd/{bidderId}` THEN Gateway SHALL encode thành `PlaceBidRequest` SBE với một correlation mới và gửi tới Server.
3. WHEN nhận response từ Server THEN Gateway SHALL publish JSON kết quả (`BID_ACCEPTED` hoặc `BID_REJECTED` kèm lý do) lên `auction/reply/{bidderId}`, kèm `requestId` gốc của FE.
4. WHEN nhận event `LotUpdated` hoặc `LotClosed` từ Server THEN Gateway SHALL publish JSON tương ứng lên `auction/events` để EMQX broadcast tới mọi FE.
5. WHEN nhận `{"type":"GET_SNAPSHOT","requestId":..}` THEN Gateway SHALL gửi `SnapshotRequest` và publish snapshot lên `auction/reply/{bidderId}`.
6. IF payload không phải JSON hợp lệ, thiếu field, sai kiểu, `amount` không phải số nguyên, hoặc tên bidder rỗng/dài quá 32 ký tự THEN Gateway SHALL publish `{"type":"ERROR","code":"INVALID_REQUEST",...}` lên `auction/reply/{bidderId}` và không gửi gì tới Server.
7. IF không nhận được response cho một correlation trong thời gian timeout cấu hình được (mặc định 2 giây) THEN Gateway SHALL publish `ERROR` với code `TIMEOUT` cho FE và xoá correlation khỏi bảng chờ.
8. IF một response đến với correlation không có trong bảng chờ (đã timeout hoặc lạ) THEN Gateway SHALL bỏ qua và ghi log, không publish gì lên `auction/reply/...`.
9. IF mất kết nối EMQX THEN Gateway SHALL tự kết nối lại và subscribe lại, Aeron vẫn chạy bình thường.

### Requirement 6: Giao diện FE

**User Story:** Là người xem/bidder, tôi muốn một trang web đơn giản thấy giá thay đổi realtime và đặt giá được, để tham gia đấu giá.

#### Acceptance Criteria
1. WHEN mở trang THEN FE SHALL kết nối EMQX qua WebSocket, subscribe `auction/events` và `auction/reply/{bidderId}`, rồi gửi `GET_SNAPSHOT` và hiển thị danh sách lot từ snapshot.
2. THE mỗi lot SHALL hiển thị: tên, giá hiện tại, tên người dẫn đầu, đồng hồ đếm ngược tới thời điểm kết thúc, trạng thái OPEN/CLOSED, và ô nhập giá gợi ý sẵn mức tối thiểu tiếp theo.
3. WHEN nhận `LotUpdated` trên `auction/events` THEN FE SHALL cập nhật lot đó và thêm một dòng vào feed hoạt động, không cần reload trang, trên mọi tab đang mở.
4. WHEN nhận `BID_REJECTED` hoặc `ERROR` THEN FE SHALL hiện thông báo lỗi dễ hiểu bằng tiếng Việt chỉ ở tab của bidder đó.
5. WHEN nhận `LotClosed` THEN FE SHALL hiện người thắng và giá thắng, và khoá nút đặt giá của lot đó.
6. WHEN người dùng mở trang lần đầu THEN FE SHALL hỏi tên hiển thị, sinh `bidderId` và lưu cả hai vào localStorage để dùng lại ở lần sau.
7. IF kết nối WebSocket tới EMQX bị mất THEN FE SHALL hiển thị trạng thái "Mất kết nối", tự kết nối lại, và lấy lại snapshot khi kết nối lại thành công.
8. THE FE SHALL là HTML/CSS/JS tĩnh, không cần bước build, dùng thư viện MQTT.js.

### Requirement 7: Chạy local

**User Story:** Là developer, tôi muốn khởi động cả hệ thống trên máy mình dễ dàng, để demo nhiều tab trình duyệt cùng đấu giá.

#### Acceptance Criteria
1. WHEN chạy `docker compose up` THEN EMQX SHALL chạy với cổng MQTT TCP (1883) cho Gateway và cổng MQTT over WebSocket (8083) cho FE.
2. WHEN Server, Gateway và EMQX đang chạy và mở FE ở hai tab với hai bidder khác nhau THEN một bid được chấp nhận ở tab A SHALL xuất hiện ở tab B trong vòng 1 giây.
3. THE FE tĩnh SHALL được Gateway phục vụ qua HTTP ở một cổng cấu hình được (mặc định 8080), để chỉ cần mở `http://localhost:8080`.

## Ngoài phạm vi
- Xác thực người dùng, phân quyền topic trên EMQX (bidderId tự khai báo, chỉ dùng cho demo).
- Lưu state bền vững / khôi phục sau khi Server restart (state nằm trong bộ nhớ; restart là bắt đầu lại). Có thể làm sau bằng Aeron Archive/Cluster.
- Nhiều Gateway cùng lúc; nhiều instance Server.
- Thanh toán, tạo lot từ FE.
