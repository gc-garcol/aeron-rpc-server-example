# Requirements Document

## Introduction

Hiện tại danh sách lot chỉ nạp một lần từ cấu hình khi Server khởi động (`AUCTION_LOTS`); muốn đấu giá món mới phải restart Server và mất toàn bộ state. Tính năng này cho phép người dùng **đăng một lot mới từ FE trong lúc hệ thống đang chạy**. Lot mới đi đúng đường RPC hiện có (FE → MQTT → Gateway → Aeron/SBE → Server), Server cấp `lotId`, và mọi FE đang mở thấy lot mới xuất hiện ngay qua broadcast, rồi đấu giá nó với cùng luật như lot cấu hình sẵn (bước giá, anti-sniping, tự đóng).

Mục "Tạo lot từ FE" trong phần Ngoài phạm vi của spec `live-auction-rpc` được đưa vào phạm vi ở đây.

## Glossary

- **Seller**: người dùng FE đăng lot; định danh bằng `bidderId` (lấy từ topic MQTT như mọi lệnh khác) và tên hiển thị.
- **Lot cấu hình**: lot nạp từ `AUCTION_LOTS` lúc khởi động; không có seller.
- **Lot đang mở**: lot ở trạng thái OPEN (chưa tới thời điểm kết thúc).

## Requirements

### Requirement 1: Lệnh tạo lot (Gateway)

**User Story:** Là seller, tôi muốn gửi thông tin món hàng qua MQTT, để mở phiên đấu giá mới mà không cần restart hệ thống.

#### Acceptance Criteria
1. WHEN nhận JSON hợp lệ `{"type":"CREATE_LOT","requestId":..,"name":..,"startingPrice":..,"minIncrement":..,"durationSeconds":..,"sellerName":..}` trên `auction/cmd/{bidderId}` THEN Gateway SHALL encode thành `CreateLotRequest` SBE với một correlation mới và gửi tới Server.
2. IF `name` (sau khi bỏ khoảng trắng hai đầu) rỗng hoặc dài quá 64 ký tự (code point) THEN Gateway SHALL trả `ERROR` `INVALID_REQUEST` và không gửi gì tới Server.
3. IF `startingPrice` hoặc `minIncrement` không phải số nguyên, hoặc ≤ 0, hoặc lớn hơn 10^15 THEN Gateway SHALL trả `ERROR` `INVALID_REQUEST` và không gửi gì tới Server.
4. IF `durationSeconds` không phải số nguyên hoặc nằm ngoài khoảng 10..86400 (10 giây tới 24 giờ) THEN Gateway SHALL trả `ERROR` `INVALID_REQUEST` và không gửi gì tới Server.
5. IF `sellerName` rỗng hoặc dài quá 32 ký tự (cùng luật với `bidderName`) THEN Gateway SHALL trả `ERROR` `INVALID_REQUEST` và không gửi gì tới Server.
6. WHEN Server chấp nhận yêu cầu THEN Gateway SHALL publish `{"type":"LOT_CREATED","requestId":..,"lotId":..,"endsAt":..}` lên `auction/reply/{bidderId}`, kèm `requestId` gốc.
7. WHEN Server từ chối yêu cầu THEN Gateway SHALL publish `{"type":"LOT_REJECTED","requestId":..,"reason":..}` lên `auction/reply/{bidderId}`.
8. THE lệnh `CREATE_LOT` SHALL tuân theo cùng cơ chế lỗi chung như `PLACE_BID`: `SERVER_UNAVAILABLE` khi chưa kết nối Server hoặc gửi thất bại, `TIMEOUT` khi quá hạn, bỏ qua response có correlation lạ.

### Requirement 2: Tạo lot (Server)

**User Story:** Là Server, tôi muốn là nơi duy nhất cấp id và mở lot, để thứ tự và tính hợp lệ của lot được quyết định trên một thread, không xung đột.

#### Acceptance Criteria
1. WHEN nhận `CreateLotRequest` hợp lệ THEN Server SHALL tạo lot OPEN với giá hiện tại = giá khởi điểm, chưa có người dẫn đầu, thời điểm kết thúc = thời điểm nhận (theo clock inject) + `durationSeconds`, và trả `LotCreated` kèm `lotId` và thời điểm kết thúc.
2. THE `lotId` của lot mới SHALL lớn hơn mọi `lotId` đang có (kể cả lot cấu hình và lot đã CLOSED), nên không bao giờ trùng.
3. WHEN tạo lot thành công THEN Server SHALL phát event `LotOpened` mang đầy đủ trạng thái lot (id, tên, giá khởi điểm, bước giá, thời điểm kết thúc, trạng thái, tên seller).
4. IF tên rỗng, giá/bước giá ≤ 0, hoặc thời lượng ngoài 10..86400 giây (request không đi qua Gateway) THEN Server SHALL trả `LotRejected` với lý do `INVALID_LOT` và không tạo lot.
5. IF số lot đang mở đã đạt giới hạn cấu hình được (mặc định 50) THEN Server SHALL trả `LotRejected` với lý do `TOO_MANY_LOTS` và không tạo lot.
6. WHEN lot mới được tạo THEN mọi luật đấu giá ở Requirement 4 của `live-auction-rpc` (bid hợp lệ, các lý do từ chối, anti-sniping, tự đóng đúng một lần với `LotClosed`) SHALL áp dụng y như lot cấu hình.
7. IF seller bid vào chính lot của mình THEN Server SHALL trả `BidRejected` với lý do `OWN_LOT` và state lot không đổi.
8. WHEN nhận `SnapshotRequest` THEN `LotSnapshot` SHALL chứa cả lot mới, kèm tên seller (rỗng với lot cấu hình).

### Requirement 3: Broadcast lot mới

**User Story:** Là người xem, tôi muốn thấy lot mới xuất hiện ngay, để không bỏ lỡ phiên đấu giá vừa mở.

#### Acceptance Criteria
1. WHEN nhận event `LotOpened` từ Server THEN Gateway SHALL publish `{"type":"LOT_OPENED", ...}` lên `auction/events` với cùng các field của một lot trong `SNAPSHOT` (gồm `minNextBid`, `status`, `bidCount`) cộng thêm `sellerId` và `sellerName`.
2. WHEN FE nhận `LOT_OPENED` THEN FE SHALL thêm lot vào danh sách (cuối danh sách), thêm một dòng vào feed hoạt động, không cần reload, trên mọi tab đang mở.
3. IF FE nhận `LOT_OPENED` cho `lotId` đã có trong state (ví dụ snapshot đã chứa nó) THEN FE SHALL không tạo bản trùng và không thêm dòng feed lần nữa.

### Requirement 4: Form đăng lot (FE)

**User Story:** Là seller, tôi muốn một form đơn giản trên trang hiện có, để đăng món hàng trong vài giây.

#### Acceptance Criteria
1. THE FE SHALL có nút "New lot" mở form gồm: tên, giá khởi điểm, bước giá, thời lượng (phút:giây hoặc chọn sẵn), với giá trị mặc định hợp lệ.
2. IF dữ liệu form vi phạm luật ở 1.2–1.4 THEN FE SHALL hiện lỗi ngay tại form và không gửi lệnh.
3. WHEN gửi form THEN FE SHALL publish `CREATE_LOT` với `sellerName` = tên hiển thị hiện tại, và khoá nút gửi cho tới khi có reply hoặc lỗi.
4. WHEN nhận `LOT_CREATED` THEN FE SHALL đóng form, hiện thông báo thành công và chọn lot mới trong danh sách.
5. WHEN nhận `LOT_REJECTED` hoặc `ERROR` cho yêu cầu tạo lot THEN FE SHALL giữ form với dữ liệu đã nhập và hiện thông báo dễ hiểu (theo ngôn ngữ UI hiện tại) cho lý do `INVALID_LOT`, `TOO_MANY_LOTS` và các mã lỗi chung.
6. WHILE lot đang chọn là lot do chính bidder hiện tại đăng THE FE SHALL hiển thị "Your lot" và khoá form đặt giá cho lot đó; FE SHALL có thông báo cho lý do `OWN_LOT`.

### Requirement 5: Tương thích và kiểm thử đầu-cuối

**User Story:** Là developer, tôi muốn tính năng mới không phá luồng cũ, để demo và test hiện có vẫn chạy.

#### Acceptance Criteria
1. WHEN chạy `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'` THEN mọi test hiện có SHALL vẫn pass.
2. WHEN Server, Gateway và EMQX chạy cùng nhau (test `auction-e2e`) và một client MQTT gửi `CREATE_LOT` THEN client đó SHALL nhận `LOT_CREATED`, một client khác SHALL nhận `LOT_OPENED` trên `auction/events`, và một `PLACE_BID` vào lot mới từ client khác SHALL được chấp nhận.
3. THE số lượng giới hạn lot đang mở SHALL đọc từ `AUCTION_MAX_OPEN_LOTS` / `auction.max.open.lots`, theo cùng quy ước cấu hình hiện có.

## Ngoài phạm vi
- Sửa, huỷ hoặc đóng sớm lot đã đăng; lên lịch lot bắt đầu trong tương lai.
- Ảnh, mô tả dài, danh mục cho lot.
- Xác thực seller (vẫn tự khai báo `bidderId` như spec gốc) và chống spam ngoài giới hạn số lot đang mở.
- Lưu lot bền vững qua restart Server.
- Dọn lot CLOSED khỏi bộ nhớ/snapshot.
