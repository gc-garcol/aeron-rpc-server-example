# Design Document

## Overview

Benchmark e2e cho đường **EMQX → Gateway → Server → Gateway → EMQX** gồm ba file trong `bench/k6/`:

| File | Chạy bởi | Vai trò |
|---|---|---|
| `lib/bench-core.mjs` | k6 và Node | Logic thuần: đọc cấu hình, lịch gửi open-loop, số tiền bid, theo dõi request đang chờ, phân loại reply, dựng tóm tắt, đánh giá bước. Không import gì của k6 hay Node. |
| `auction-mqtt.js` | `k6 run` | Vỏ mỏng: `setup()` tạo lot benchmark, mỗi VU giữ một kết nối MQTT và gửi theo lịch, ghi metric, `handleSummary` in và ghi JSON. |
| `find-max.mjs` | `node` | Chạy `k6 run auction-mqtt.js` nhiều bước, đọc JSON tóm tắt từng bước, dừng ở bước không đạt và báo RPS bền vững tối đa. |

Thay đổi so với requirements đã duyệt: **2.1 đổi `find-max.sh` thành `find-max.mjs`**. Lý do là vòng lặp tìm trần cần đọc JSON và so ngưỡng. Viết bằng Node thì test được bằng `node --test` với runner giả (Requirement 3.2), còn shell thì không. Node 24 đã có trong toolchain.

Không đụng code Server, Gateway hay FE (Requirement 3.1).

## Kết quả spike (k6 v1.5.0, EMQX local, 2026-12-10)

Spike nằm ở scratchpad, không commit:

1. `import { Client } from 'k6/x/mqtt'` chạy được với k6 1.5.0. k6 tự provision một binary riêng (`k6 v1.8.3` + `k6/x/mqtt v0.2.0`) và cache ở `~/Library/Caches/k6`. Lần chạy đầu cần mạng. Pragma `"use k6 with k6/x/mqtt = 0.2.0";` ghim được phiên bản. Cả hai điều đã chạy thử.
2. `client.connect()` **không chặn**: code sau `connect()` chạy ngay. Iteration của VU kéo dài tới khi gọi `client.end()`, nhờ event loop. Một VU giữ kết nối dài và gửi bằng `setInterval` hoạt động tốt: 4 VU × 5 s, 240/240 echo về, p90 3 ms.
3. `setup()` dạng `async` có thể `await` một Promise bọc quanh connect/subscribe/publish/message, và trả dữ liệu cho VU. Hàm `setup()` đồng bộ thì trả về **trước** khi reply tới, nên không dùng được.
4. Không có `TextDecoder` (`ReferenceError`). Payload là `ArrayBuffer`, nên cần tự decode UTF-8.
5. Mã thoát: threshold vượt → 99, `setup()` throw → 107, lỗi connect không bắt → 255.
6. Nếu mỗi tick `setInterval` chỉ gửi một request thì bị trôi nhịp: gửi 240 thay vì 250 (−4%), không đạt mức ≤ 1% của 1.5. Vì vậy lịch gửi phải tính theo thời gian tuyệt đối (xem Lịch gửi).

## Architecture

```mermaid
sequenceDiagram
    participant S as setup() (seller)
    participant V as VU i (bidder)
    participant E as EMQX
    participant G as Gateway
    participant SV as Server
    S->>E: CREATE_LOT on auction/cmd/bench-<run>-seller
    E->>G: ...
    G->>SV: CreateLotRequest (Aeron/SBE)
    SV-->>G: LotCreated
    G-->>E: LOT_CREATED on auction/reply/bench-<run>-seller
    E-->>S: lotId
    Note over V: subscribe auction/reply/bench-<run>-<i>, then start ticker
    loop every tick (10 ms)
        V->>E: PLACE_BID / GET_SNAPSHOT x (due - sent)
    end
    E-->>V: BID_ACCEPTED / BID_REJECTED / SNAPSHOT / ERROR
    Note over V: match requestId, record latency from intended time
```

`find-max.mjs` gọi `k6 run` tuần tự: bước 1 tạo lot, các bước sau truyền `LOT_ID` của bước 1. Như vậy cả lần tìm trần chỉ tốn một lot, không chạm giới hạn `AUCTION_MAX_OPEN_LOTS` (mặc định 50, mỗi lot benchmark mở 24 h).

## Components and Interfaces

### `lib/bench-core.mjs`

```js
export function parseConfig(env)            // -> Config | throws Error('RATE must be a positive number')
export function schedule(perVuRate)         // -> { dueCount(elapsedMs), intendedAt(k) }
export function createBidder(minIncrement)  // -> { nextAmount(), onReply(reply) }
export function createTracker({ timeoutMs, warmupEndMs }) // -> Tracker
export function classify(reply)             // -> { kind: 'accepted'|'rejected'|'snapshot'|'error', code }
export function decodeUtf8(arrayBuffer)     // -> string
export function buildSummary(k6Data, config, lotId) // -> Summary
export function evaluateStep(summary, criteria)     // -> { pass, reasons[] }
export async function findMax(options, runStep)     // -> { maxRps, steps[], stopReason }

// helpers so the k6 shell holds no logic
export function sellerId(runId), bidderId(runId, vu)          // ids matching ^[A-Za-z0-9_-]{1,64}$
export function createLotCommand(runId, requestId)            // CREATE_LOT payload
export function lotIdFromReply(reply)                         // lotId | throws Error('create lot failed: ...')
export function nextCommand(workload, { requestId, lotId, bidder }) // PLACE_BID | GET_SNAPSHOT payload
export function buildOptions(config)                          // k6 options (scenario, thresholds, trend stats)
export function formatSummary(summary)                        // text table for stdout
export function parseFindMaxConfig(env)                       // START_RATE, STEP, MAX_RATE, STEP_DURATION + thresholds
export function checkK6Exit(code, stderr)                     // ok for 0 / 99, throws otherwise
export function findMaxExitCode(result)                       // 0, or 1 when maxRps === null
```

**Config** (Requirement 1.1, 1.2). Biến môi trường và mặc định:

| Biến | Mặc định | Ràng buộc |
|---|---|---|
| `MQTT_URL` | `mqtt://localhost:1883` | chuỗi không rỗng |
| `WORKLOAD` | `bid` | `bid` \| `snapshot` |
| `RATE` | bắt buộc | số > 0 |
| `VUS` | `10` | số nguyên > 0, ≤ `RATE` (để mỗi VU gửi ít nhất 1 request mỗi giây) |
| `DURATION` | `30` (giây) | số nguyên > 0 |
| `WARMUP` | `5` (giây) | số nguyên ≥ 0 |
| `TIMEOUT_MS` | `5000` | số nguyên > 0 |
| `MAX_ERROR_RATE` | `0.01` | 0..1 |
| `P99_SLO_MS` | `500` | số > 0 |
| `LOT_ID` | không có | số nguyên > 0; có thì `setup()` không tạo lot mới |
| `SUMMARY_FILE` | không có | đường dẫn file JSON |

Giá trị sai sẽ throw `Error` nêu tên biến. `auction-mqtt.js` gọi `parseConfig` ở init context, nên k6 dừng trước `setup()` và chưa gửi request nào.

**Lịch gửi** (1.5). Mỗi VU có `perVuRate = RATE / VUS`. `dueCount(elapsedMs) = floor(elapsedMs × perVuRate / 1000)` và `intendedAt(k) = k × 1000 / perVuRate`. Mỗi tick (10 ms) VU gửi `dueCount(now − start) − sent` request, mỗi request mang thời điểm dự kiến của nó. Nhịp gửi không trôi theo độ trễ của `setInterval`, và latency tính từ `intendedAt` (open-loop, tránh coordinated omission).

**Bidder** (1.6). Lot benchmark có `startingPrice = 1000`, `minIncrement = 1`. VU giữ `floor` là giá tối thiểu đã biết, `floor = max(floor, accepted.amount + minIncrement, rejected.minNextBid)`. `nextAmount()` trả `max(floor, lastSent + minIncrement)`, tăng ngặt theo từng VU. Các VU vẫn tranh nhau, nên sẽ có `BID_TOO_LOW` / `ALREADY_LEADING`: đó là thành công (Server đã xử lý) và được báo theo lý do. Giá trị tăng vài nghìn mỗi giây nên còn rất xa trần `10^15` của `LotLimits`.

**Tracker** (1.7–1.9):
- `sent(requestId, intendedAtMs)`: ghi request đang chờ. Request có `intendedAt < warmupEndMs` được đánh dấu warmup.
- `reply(json, nowMs)`: tìm theo `requestId`. Khớp thì xoá khỏi danh sách chờ và trả `{ measured, latencyMs, kind, code }`. Không khớp thì trả `{ unmatched: true }`.
- `ERROR` không có `requestId` (Gateway trả `SERVER_BUSY` khi hàng đợi lệnh 4096 đầy, `GatewayRuntime.offerCommand`) được gán cho request **cũ nhất** đang chờ của VU đó. Nó tính là lỗi `SERVER_BUSY`, không ghi latency. Nếu không gán, request đó sẽ bị đếm thêm một lần là mất. Gán theo FIFO chỉ gần đúng về việc *request nào* bị busy, còn số đếm thì đúng.
- `expire(nowMs)`: trả các request quá `timeoutMs` → mất.
- `drain()`: mọi request còn treo lúc kết thúc → mất.
- Request warmup không trả `measured: true`, nên vỏ k6 không ghi metric cho chúng.

**Summary** (1.11). JSON:

```json
{ "workload": "bid", "rate": 500, "vus": 10, "durationS": 30, "lotId": 4,
  "sent": 15000, "replies": 14990, "rps": 499.7,
  "accepted": 9000, "rejected": { "BID_TOO_LOW": 5000, "ALREADY_LEADING": 990 },
  "errors": { "TIMEOUT": 0, "SERVER_UNAVAILABLE": 0, "SERVER_BUSY": 0, "INVALID_REQUEST": 0 },
  "lost": 10, "unmatched": 0, "errorRate": 0.00067,
  "latencyMs": { "min": 1, "p50": 3, "p90": 6, "p99": 18, "p99_9": 40, "max": 55 } }
```

`rps = replies (các request đo được) / DURATION`. Cửa sổ đo được xác định theo **thời điểm dự kiến gửi** nằm trong `[WARMUP, WARMUP + DURATION)`. Ở trạng thái ổn định, con số này bằng số reply trên giây theo Glossary. Cách tính này tránh đếm lẫn reply của warmup. `errorRate = (errors + lost) / sent đo được`.

**`evaluateStep`** (Glossary "Bước đạt", 2.2): đạt khi `errorRate ≤ MAX_ERROR_RATE`, `p99 ≤ P99_SLO_MS` và `rps ≥ 0.95 × rate`. Hàm trả về từng lý do không đạt.

**`findMax(options, runStep)`** (2.1–2.3): `runStep(rate, lotId) → Promise<Summary>` được inject. Vòng lặp chạy rate = `START_RATE`, `+STEP`, … ≤ `MAX_RATE`. Nó dừng ở bước không đạt (`stopReason: 'FAILED'` kèm lý do) hoặc khi chạy xong `MAX_RATE` (`'MAX_RATE_REACHED'`). `maxRps` là `rps` của bước đạt cuối cùng, hoặc `null` nếu bước đầu đã không đạt.

### `auction-mqtt.js` (vỏ k6, không có logic riêng)

- Dòng đầu có `"use k6 with k6/x/mqtt = 0.2.0";`.
- `options`: scenario `per-vu-iterations` với `vus: VUS`, `iterations: 1`, `maxDuration = WARMUP + DURATION + TIMEOUT_MS + 30 s`. `summaryTrendStats: ['min','med','p(90)','p(99)','p(99.9)','max']`.
- `thresholds`:
  - `auction_rpc_failed: ['rate<=MAX_ERROR_RATE']` (Rate: true cho lỗi/mất, false cho thành công);
  - `auction_rpc_duration: ['p(99)<=P99_SLO_MS']`;
  - các submetric `auction_rpc_errors{code:X}: ['count>=0']` và `auction_rpc_rejected{reason:Y}: ['count>=0']`, với mỗi mã và lý do đã biết. Chúng chỉ có mặt để k6 đưa số đếm theo tag vào dữ liệu của `handleSummary`; nếu không có threshold thì k6 không tách submetric.
- Metric: Trend `auction_rpc_duration` (ms), Counter `auction_rpc_sent`, `auction_rpc_ok`, `auction_rpc_rejected` (tag `reason`), `auction_rpc_errors` (tag `code`), `auction_rpc_lost`, `auction_rpc_unmatched`, Rate `auction_rpc_failed`.
- `async setup()`: nếu có `LOT_ID` thì trả luôn. Nếu không, kết nối với `bidderId = bench-<runId>-seller`, gửi `CREATE_LOT` (`name: "bench <runId>"`, `durationSeconds: 86400`, `startingPrice: 1000`, `minIncrement: 1`, `sellerName: "bench"`), rồi chờ `LOT_CREATED` tối đa `TIMEOUT_MS`. Seller có id khác mọi bidder nên không bị `OWN_LOT`. `runId` = `Date.now().toString(36)`, nên id hợp `^[A-Za-z0-9_-]{1,64}$`.
- `default(data)`: `bidderId = bench-<runId>-<vu>`, `client_id` giống `bidderId`.
  1. Ở `connect`: `subscribe(reply, {qos:1})` (đồng bộ, xong mới chạy tiếp), rồi mới bắt đầu ticker.
  2. Mỗi tick: gửi theo lịch và gọi `expire`.
  3. Hết `WARMUP + DURATION`: ngừng gửi, chờ `TIMEOUT_MS`, `drain()`, rồi `end()`.

  `publish` dùng QoS 1, giống FE.
- `handleSummary(data)`: `buildSummary` → `{ stdout: bảng chữ, [SUMMARY_FILE]: JSON }`.

### `find-max.mjs`

Đọc `MQTT_URL`, `START_RATE`, `STEP`, `MAX_RATE`, `STEP_DURATION` cùng các ngưỡng từ env. `runStep` gọi `spawnSync('k6', ['run', '-q', 'auction-mqtt.js'], { env: {..., RATE, DURATION: STEP_DURATION, SUMMARY_FILE, LOT_ID} })`.
- Mã thoát 0 hoặc 99 thì đọc JSON. 99 chỉ có nghĩa là vượt threshold; quyết định đạt/không đạt là của `evaluateStep`.
- Mã khác (107, 255, …) thì dừng ngay với lỗi, kèm stderr của k6.

Cuối cùng in bảng các bước và `maxRps`. Mã thoát là 0, hoặc 1 nếu `maxRps === null`.

## Data Models

- Lệnh gửi (đúng như FE, `FeCommandParser`):
  - `{"type":"PLACE_BID","requestId","lotId","amount","bidderName"}`
  - `{"type":"GET_SNAPSHOT","requestId"}`
  - `{"type":"CREATE_LOT","requestId","name","startingPrice","minIncrement","durationSeconds","sellerName"}`
- Reply (`ReplyJson`): `BID_ACCEPTED`, `BID_REJECTED{reason,minNextBid}`, `SNAPSHOT`, `LOT_CREATED{lotId}`, `LOT_REJECTED{reason}`, `ERROR{requestId?,code,message}`.
- `requestId` = `<vu>-<seq>`, tối đa 64 ký tự (giới hạn của Gateway), duy nhất trong VU. Mỗi VU có topic reply riêng.

## Error Handling

| Tình huống | Hành vi |
|---|---|
| Env sai | `parseConfig` throw ở init → k6 dừng, chưa có request nào (1.2) |
| Broker không tới được trong `setup()` | Promise reject với `MQTT_URL` trong thông báo → k6 thoát 107 |
| `LOT_REJECTED` / hết `TIMEOUT_MS` khi tạo lot | throw `Error("create lot failed: TOO_MANY_LOTS")` hoặc `"... no reply in N ms (is the gateway running?)"` (1.3) |
| VU mất kết nối giữa chừng | Sự kiện `error` được log. Request đang chờ hết hạn thành mất, và hiện trong `errorRate` |
| Reply lạ / JSON hỏng | `auction_rpc_unmatched` +1, bỏ qua |
| `SERVER_BUSY` không có `requestId` | Gán FIFO, xem Tracker |
| `find-max` gặp mã thoát k6 không phải 0/99 | Dừng, in stderr, thoát 2 |

## Testability

- **Seam chính**: toàn bộ quyết định nằm trong `bench-core.mjs`. Đây là các hàm thuần, thời gian truyền vào dưới dạng tham số, không đọc đồng hồ. Test bằng `node --test` (`bench/k6/test/bench-core.test.mjs`), cùng kiểu với `frontend/test`.
- **`findMax`** nhận `runStep` inject, nên test bằng runner giả trả về các Summary dựng sẵn. Không cần k6 hay broker.
- **`buildSummary`** nhận đối tượng `data` giống `handleSummary` của k6. Test dùng một fixture JSON chụp từ lần chạy k6 thật (`bench/k6/test/fixtures/k6-summary.json`), để bắt khi k6 đổi định dạng.
- **Vỏ k6** (`auction-mqtt.js`, phần spawn của `find-max.mjs`) không có test tự động: test cần k6, mạng (lần provision đầu) và cả stack, trái với 3.3. Phần này kiểm bằng smoke run thủ công trên stack `docker compose` ở task cuối.
- Không thêm test Java. `./mvnw verify` phải giữ nguyên kết quả (3.3).

## Correctness Properties

- **P-1**: Với mọi `perVuRate > 0` và mọi `elapsedMs ≥ 0`, `dueCount` không giảm, và `|dueCount(T) − perVuRate × T / 1000| < 1`. Suy ra tổng số request gửi của `VUS` VU trong `DURATION` lệch < `VUS` so với `RATE × DURATION`, và ≤ 1% khi `RATE × DURATION ≥ 100 × VUS`. *Validates: 1.5*
- **P-2**: Với mọi chuỗi reply, các số tiền `nextAmount()` trả về tăng ngặt và không bao giờ nhỏ hơn `minNextBid` của reply gần nhất đã thấy. *Validates: 1.6*
- **P-3**: Với mọi chuỗi `sent` / `reply` / `expire` / `drain`, mỗi request đo được kết thúc **đúng một lần**, ở đúng một trong các trạng thái ok, rejected, error, lost. Nghĩa là `sent = ok + rejected + errors + lost`, và request warmup không vào số nào. *Validates: 1.7, 1.8, 1.9*
- **P-4**: `findMax` không bao giờ báo `maxRps` lớn hơn `rps` của một bước đạt, và không bao giờ chạy tiếp sau bước không đạt đầu tiên. *Validates: 2.2, 2.3*

## Đổi tài liệu (thuộc task cuối, không phải task riêng)

- README: thêm mục "Benchmark" với lệnh chạy và ghi chú rằng lần đầu k6 cần mạng để provision `k6/x/mqtt`.
- Lệnh full suite trong README và CLAUDE.md: thêm `'bench/k6/test/*.test.mjs'` vào `node --test`.
