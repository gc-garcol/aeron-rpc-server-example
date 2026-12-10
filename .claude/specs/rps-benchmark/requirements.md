# Requirements Document

## Introduction

Hiện chưa có cách nào trả lời câu hỏi "hệ thống chịu được bao nhiêu RPS". Tính năng này thêm một **benchmark end-to-end** cho đường RPC **EMQX → Gateway → Server → Gateway → EMQX**: script k6 dùng extension chính thức `k6/x/mqtt`, đóng vai nhiều FE, gửi JSON lên `auction/cmd/{bidderId}` và chờ reply trên `auction/reply/{bidderId}`. Kết quả là RPS và latency của cả tuyến, cùng **RPS bền vững tối đa** khi chạy chế độ tìm trần.

Benchmark chạy được với hệ thống local (`docker compose` + jar) lẫn trên k8s, chỉ cần đổi địa chỉ broker. Spec này không đo riêng từng tầng (Server qua Aeron, Gateway): nếu số đo e2e cho thấy cần, đó là spec sau.

### Vì sao k6

- Không phải tự viết load generator, histogram, báo cáo và tích hợp dashboard. k6 đã cài trên máy (v1.5.0) và tự resolve `k6/x/mqtt` khi script import, không cần build xk6.
- `k6/x/mqtt` không có metric request/reply. Latency RPC phải tự đo bằng `Trend`, khớp reply với request theo `requestId`.
- Mỗi VU giữ một kết nối MQTT, và VU bị chặn tới khi gọi `client.end()`. Vì vậy không dùng được các executor arrival-rate (mỗi iteration là một request) mà không phải mở lại kết nối cho từng request. Thay vào đó, mỗi VU tự giữ nhịp gửi bằng `setInterval` trong một kết nối dài. Design phải kiểm chứng điểm này trước khi chốt.

## Glossary

- **Request**: một lệnh RPC (`PLACE_BID`, `GET_SNAPSHOT`) gửi đi và chờ đúng một reply.
- **RPS**: số reply nhận được mỗi giây trong cửa sổ đo (không tính warmup).
- **Thành công**: request nhận được reply nghiệp vụ, kể cả `BID_REJECTED` (Server đã xử lý xong). **Lỗi**: reply `ERROR` (`TIMEOUT`, `SERVER_UNAVAILABLE`, `SERVER_BUSY`, `INVALID_REQUEST`). **Mất**: không có reply trước khi hết timeout request.
- **Open-loop**: gửi theo nhịp cố định (target RPS) bất kể reply về chậm. Latency tính từ **thời điểm lẽ ra phải gửi**, để không bị coordinated omission.
- **Lot benchmark**: lot do công cụ tự tạo bằng `CREATE_LOT` cho lần chạy, để không đụng lot của người dùng.
- **Bước đạt**: một lần chạy ở một target RPS mà tỉ lệ lỗi + mất ≤ ngưỡng lỗi, p99 ≤ SLO, và RPS đạt được ≥ 95% target.

## Requirements

### Requirement 1: Benchmark e2e với k6

**User Story:** Là developer, tôi muốn đo toàn tuyến bằng k6, để có con số giống tải người dùng thật mà không phải tự viết load generator.

#### Acceptance Criteria
1. THE script `bench/k6/auction-mqtt.js` SHALL chạy bằng `k6 run` và nhận cấu hình qua biến môi trường: `MQTT_URL` (mặc định `mqtt://localhost:1883`), `WORKLOAD` (`bid` | `snapshot`), `RATE` (target RPS tổng), `VUS` (số bidder ảo = số kết nối MQTT), `DURATION`, `WARMUP`, `TIMEOUT_MS`, `MAX_ERROR_RATE`, `P99_SLO_MS`.
2. IF một biến bắt buộc thiếu, không parse được, hoặc ≤ 0 (`RATE`, `VUS`, `DURATION`) THEN script SHALL dừng trước khi gửi request nào, với thông báo nêu tên biến sai.
3. WHEN bắt đầu (trong `setup()`) THEN script SHALL tạo một lot benchmark bằng `CREATE_LOT` (thời lượng 86400 giây, bước giá nhỏ) và mọi `PLACE_BID` chỉ nhắm vào lot đó. IF tạo lot bị từ chối hoặc không có reply THEN script SHALL dừng với thông báo nêu lý do.
4. WHEN một VU bắt đầu THEN nó SHALL kết nối với `client_id` và `bidderId` riêng, subscribe `auction/reply/{bidderId}` xong rồi mới gửi lệnh đầu tiên.
5. WHILE đang đo THE mỗi VU SHALL gửi theo nhịp `RATE / VUS` request mỗi giây (open-loop), kể cả khi reply về chậm. Tổng số request gửi SHALL lệch không quá 1% so với `RATE × DURATION`.
6. WHILE workload là `bid` THE mỗi VU SHALL gửi `PLACE_BID` với số tiền tăng dần (lớn hơn giá cao nhất mà VU đã biết ít nhất một bước giá). WHILE workload là `snapshot` THE VU SHALL gửi `GET_SNAPSHOT`.
7. WHEN mỗi request được gửi THEN nó SHALL mang `requestId` duy nhất. Reply khớp `requestId` SHALL ghi latency vào Trend `auction_rpc_duration` (ms) và tăng counter theo kết quả (`auction_rpc_ok`, `auction_rpc_rejected`, `auction_rpc_errors` gắn tag `code`). Reply không khớp request nào SHALL tăng `auction_rpc_unmatched` và bị bỏ qua.
8. WHEN hết `TIMEOUT_MS` mà request chưa có reply THEN request đó SHALL được tính vào `auction_rpc_lost`, kể cả các request còn treo lúc kết thúc.
9. THE request gửi trong `WARMUP` SHALL không được tính vào các metric ở 1.7–1.8.
10. THE script SHALL khai báo `thresholds`: tỉ lệ lỗi + mất ≤ `MAX_ERROR_RATE` (mặc định 1%) và p99 của `auction_rpc_duration` ≤ `P99_SLO_MS`. IF vượt ngưỡng THEN `k6 run` SHALL thoát với mã khác 0 (k6 dùng mã 99).
11. WHEN chạy xong THEN script SHALL in tóm tắt (RPS đạt được, latency p50/p90/p99/p99.9/max, số ok / rejected / lỗi theo mã / mất / lạ) và ghi cùng nội dung ra JSON khi có `SUMMARY_FILE`.

### Requirement 2: Tìm trần RPS

**User Story:** Là developer, tôi muốn tự động tìm RPS tối đa của toàn tuyến, để trả lời thẳng câu hỏi "chịu được bao nhiêu".

#### Acceptance Criteria
1. THE script `bench/k6/find-max.mjs` (Node) SHALL chạy `auction-mqtt.js` nhiều bước. Bước đầu dùng `START_RATE`, mỗi bước sau cộng thêm `STEP`, mỗi bước dài `STEP_DURATION`, tối đa tới `MAX_RATE`.
2. WHEN một bước không đạt (Glossary) hoặc đã tới `MAX_RATE` THEN script SHALL dừng và in **RPS bền vững tối đa** (RPS đạt được của bước đạt cuối cùng), bảng kết quả từng bước và lý do dừng.
3. IF ngay bước đầu đã không đạt THEN script SHALL báo không tìm được trần, in số liệu bước đầu và thoát với mã khác 0.

### Requirement 3: Không ảnh hưởng hệ thống

**User Story:** Là developer, tôi muốn thêm benchmark mà không đổi hành vi hệ thống đang có.

#### Acceptance Criteria
1. Spec này SHALL không thay đổi giao thức SBE, JSON hay code của Server/Gateway/FE; benchmark chỉ là client MQTT bên ngoài.
2. THE logic thuần của script k6 (đọc cấu hình, sinh số tiền bid, khớp reply, phân loại kết quả, đánh giá bước đạt) SHALL nằm trong module ES riêng, test được bằng `node --test` như `frontend/js/auction-state.js`.
3. THE toàn bộ test hiện có (`./mvnw verify`, `node --test`) SHALL vẫn pass. Test mới không bắt buộc phải có k6 cài sẵn.

## Ngoài phạm vi

- MQTT over WebSocket từ trình duyệt thật (k6 dùng `mqtt://` TCP 1883, cùng broker).
- Đo riêng Server qua Aeron/SBE (bỏ MQTT/Gateway) hay đo riêng Gateway.
- Chế độ closed-loop (giữ cố định số request đang chờ): chỉ đo open-loop theo target RPS.
- Tối ưu hiệu năng Server/Gateway: spec này chỉ đo, tối ưu là spec sau dựa trên số đo.
- Microbenchmark JMH cho `AuctionBook` hay codec SBE.
- Chạy benchmark trong CI hay đặt ngưỡng RPS bắt buộc (máy CI không đủ ổn định để so).
- Workload `CREATE_LOT` (bị giới hạn bởi `AUCTION_MAX_OPEN_LOTS`).
- Dashboard Grafana: k6 xuất được sẵn (`--out`), không cấu hình trong spec này.
