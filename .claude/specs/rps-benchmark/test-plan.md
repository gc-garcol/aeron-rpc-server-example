# Test Plan

## Test environment
- Stack: Node 24 `node:test` + `node:assert/strict` (giống `frontend/test`), k6 1.5.0 (tự provision k6 1.8.3 + `k6/x/mqtt` 0.2.0) chỉ dùng cho smoke thủ công. Java/Maven không đổi.
- Test file: `bench/k6/test/bench-core.test.mjs` (core), `bench/k6/test/find-max.test.mjs` (tìm trần). Fixture: `bench/k6/test/fixtures/k6-summary.json`.
- Focused test command: `node --test --test-name-pattern='<tên test>' bench/k6/test/`
- Full suite command: `./mvnw verify && node --test 'frontend/test/**/*.test.mjs' 'bench/k6/test/*.test.mjs'`
- Baseline: chưa chạy (task 0).

## Test cases

Mọi test đều là unit (Node, không cần k6 hay broker), trừ TC-3.2 và TC-3.3 là bước kiểm tra ở task cuối.

### Cấu hình (`parseConfig`, `buildOptions`)

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.1 | 1.1 | unit | Given chỉ có `RATE=100`, when parse, then các mặc định: `mqtt://localhost:1883`, `bid`, vus 10, duration 30, warmup 5, timeout 5000, maxErrorRate 0.01, p99Slo 500, lotId null, summaryFile null | `parseConfig appliesDefaults` |
| TC-1.2 | 1.1 | unit | Given đủ mọi biến, when parse, then mọi giá trị được đọc và đổi kiểu đúng (`WORKLOAD=snapshot`, `LOT_ID=7`, …) | `parseConfig readsEveryVariable` |
| TC-1.3 | 1.2 | unit | Given không có `RATE`, when parse, then throw với thông báo chứa `RATE` | `parseConfig requiresRate` |
| TC-1.4 | 1.2 | unit | Given `RATE` là `0`, `-5`, `abc`, when parse, then throw chứa `RATE` | `parseConfig rejectsNonPositiveOrNonNumericRate` |
| TC-1.5 | 1.2 | unit | Given `VUS` là `0`, `1.5`, hoặc lớn hơn `RATE`, when parse, then throw chứa `VUS` | `parseConfig rejectsInvalidVus` |
| TC-1.6 | 1.2 | unit | Given `DURATION=0`, `WARMUP=-1`, `TIMEOUT_MS=0`, when parse, then throw nêu đúng tên biến | `parseConfig rejectsInvalidDurations` |
| TC-1.7 | 1.2 | unit | Given `WORKLOAD=foo`, `MAX_ERROR_RATE=1.5`, `P99_SLO_MS=0`, `LOT_ID=x`, when parse, then throw nêu đúng tên biến | `parseConfig rejectsInvalidEnumsAndLimits` |
| TC-1.8 | 1.10 | unit | Given config `maxErrorRate 0.02`, `p99Slo 300`, when `buildOptions`, then thresholds `auction_rpc_failed: ['rate<=0.02']`, `auction_rpc_duration: ['p(99)<=300']` | `buildOptions setsSloThresholds` |
| TC-1.9 | 1.7, 1.11 | unit | When `buildOptions`, then có threshold `count>=0` cho `auction_rpc_errors{code:X}` với mọi mã lỗi đã biết và `auction_rpc_rejected{reason:Y}` với mọi lý do reject, và `summaryTrendStats` gồm `min, med, p(90), p(99), p(99.9), max` | `buildOptions exposesTaggedCountsToSummary` |
| TC-1.10 | 1.1, 1.5 | unit | Given vus 4, warmup 5, duration 30, timeout 5000, when `buildOptions`, then scenario `per-vu-iterations`, vus 4, iterations 1, maxDuration `70s` | `buildOptions sizesScenarioFromConfig` |

### Id và lệnh

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.11 | 1.3, 1.4 | unit | Given runId bất kỳ từ `Date.now().toString(36)`, when tạo `sellerId` và `bidderId(runId, 1..1000)`, then mọi id khớp `^[A-Za-z0-9_-]{1,64}$` và seller khác mọi bidder | `ids areValidAndSellerIsNeverABidder` |
| TC-1.12 | 1.3 | unit | When `createLotCommand(runId, rid)`, then `CREATE_LOT` có `durationSeconds 86400`, `startingPrice 1000`, `minIncrement 1`, `sellerName 'bench'`, name `bench <runId>` (≤ 64 ký tự), `requestId rid` | `createLotCommand opensDayLongCheapLot` |
| TC-1.13 | 1.3 | unit | Given `LOT_CREATED{lotId:9}`, when `lotIdFromReply`, then 9 | `lotIdFromReply returnsCreatedLotId` |
| TC-1.14 | 1.3 | unit | Given `LOT_REJECTED{reason:'TOO_MANY_LOTS'}` hoặc `ERROR{code:'SERVER_UNAVAILABLE'}`, when `lotIdFromReply`, then throw chứa reason/code | `lotIdFromReply throwsWithReason` |
| TC-1.15 | 1.6, 1.7 | unit | Given workload `bid`, when `nextCommand`, then `PLACE_BID` có `requestId`, `lotId`, `amount` từ bidder, `bidderName`; given `snapshot` then đúng `{type:'GET_SNAPSHOT', requestId}` | `nextCommand buildsCommandForWorkload` |
| TC-1.16 | 1.7 | unit | Given VU 999 gửi 10^6 request, when sinh requestId, then mọi id duy nhất và ≤ 64 ký tự | `requestIds areUniqueAndShort` |

### Lịch gửi (`schedule`)

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.17 | 1.5 | unit | Given 50/s, then `dueCount(0)=0`, `dueCount(1000)=50`, `intendedAt(3)=60` | `schedule countsDueRequestsByElapsedTime` |
| TC-1.18 | 1.5 | unit | Given 2.5/s, then `dueCount(399)=0`, `dueCount(400)=1`, `dueCount(999)=2`, `dueCount(1200)=3` | `schedule handlesFractionalRates` |
| TC-1.19 | 1.5 | unit | Given 100/s và các tick bị trễ không đều (0, 37, 250, 251, 1000 ms), when gửi bù theo `dueCount − sent`, then sau 1000 ms đã gửi đúng 100 với `intendedAt` cách đều 10 ms | `schedule catchesUpAfterLateTicks` |

### Bidder

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.20 | 1.6 | unit | Given bidder mới, when gọi `nextAmount` 3 lần không có reply, then 1000, 1001, 1002 | `bidder startsAtStartingPriceAndSteps` |
| TC-1.21 | 1.6 | unit | Given `BID_REJECTED{minNextBid:5000}`, then `nextAmount() ≥ 5000` | `bidder jumpsToMinNextBidAfterRejection` |
| TC-1.22 | 1.6 | unit | Given `BID_ACCEPTED{amount:7000}`, then `nextAmount() ≥ 7001` | `bidder bidsAboveOwnAcceptedAmount` |
| TC-1.23 | 1.6 | unit | Given floor 5000 rồi một reply cũ `minNextBid 2000`, then `nextAmount()` không tụt dưới 5000 | `bidder ignoresStaleLowerReplies` |

### Phân loại, decode, tracker

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.24 | 1.7 | unit | `BID_ACCEPTED` → accepted; `BID_REJECTED{reason:'BID_TOO_LOW'}` → rejected/`BID_TOO_LOW`; `SNAPSHOT` → ok; `ERROR{code:'TIMEOUT'}` → error/`TIMEOUT` | `classify mapsEveryReplyType` |
| TC-1.25 | 1.7 | unit | Given bytes UTF-8 của `{"name":"Đồng hồ"}`, when `decodeUtf8`, then đúng chuỗi gốc; ASCII cũng đúng | `decodeUtf8 decodesMultiByteText` |
| TC-1.26 | 1.7 | unit | Given request `r1` dự kiến lúc 100, when reply `r1` lúc 130, then `measured`, latency 30, kind đúng; reply `r1` lần nữa → unmatched | `tracker matchesReplyOnceAndMeasuresFromIntendedTime` |
| TC-1.27 | 1.7 | unit | Given reply có `requestId` lạ, hoặc payload không phải JSON, then unmatched và danh sách chờ không đổi | `tracker reportsUnknownOrBrokenRepliesAsUnmatched` |
| TC-1.28 | 1.8 | unit | Given timeout 1000 và request dự kiến lúc 0, when `expire(999)` then rỗng; `expire(1000)` then trả request đó là lost một lần, `expire(2000)` không trả lại | `tracker expiresRequestsAtTimeout` |
| TC-1.29 | 1.8 | unit | Given 3 request chưa có reply lúc kết thúc, when `drain()`, then cả 3 là lost và danh sách chờ rỗng | `tracker drainsPendingAsLost` |
| TC-1.30 | 1.9 | unit | Given warmupEnd 5000, request dự kiến lúc 4990 có reply, request lúc 4999 hết hạn, then cả hai `measured: false`; request lúc 5000 có `measured: true` | `tracker excludesWarmupRequests` |
| TC-1.31 | 1.7 | unit | Given 2 request đang chờ, when `ERROR{code:'SERVER_BUSY'}` không có `requestId`, then request **cũ nhất** kết thúc là error `SERVER_BUSY`, không có latency; khi không còn request chờ thì unmatched | `tracker attributesBusyErrorToOldestPending` |

### Tóm tắt (`buildSummary`, `formatSummary`)

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-1.32 | 1.11 | unit | Given fixture `k6-summary.json` (chụp từ k6 thật), when `buildSummary(data, config, lotId)`, then sent, replies, `rps = replies / duration`, accepted, rejected theo lý do, errors theo mã, lost, unmatched, errorRate, latency min/p50/p90/p99/p99_9/max đúng với số trong fixture | `buildSummary readsK6Metrics` |
| TC-1.33 | 1.11 | unit | Given data k6 không có metric nào của benchmark (không gửi được request nào), when `buildSummary`, then mọi số đếm 0, rps 0, latency null, không throw | `buildSummary toleratesMissingMetrics` |
| TC-1.34 | 1.11 | unit | When `formatSummary`, then text có dòng RPS, p50/p90/p99/p99.9/max, accepted, từng lý do rejected, từng mã lỗi, lost, unmatched | `formatSummary printsEveryField` |

### Tìm trần

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-2.1 | 2.1 | unit | Given `START_RATE=100, STEP=100, MAX_RATE=1000, STEP_DURATION=20`, when `parseFindMaxConfig`, then đọc đúng; thiếu/sai (≤ 0, `MAX_RATE < START_RATE`) → throw nêu tên biến | `parseFindMaxConfig validatesSteps` |
| TC-2.2 | 2.2 | unit | Given summary errorRate 0.01, p99 = SLO, rps = 95% target, when `evaluateStep`, then pass (các biên là đạt) | `evaluateStep passesOnBoundaries` |
| TC-2.3 | 2.2 | unit | Given lần lượt errorRate 0.011, p99 SLO+1, rps 94.9% target, then fail, mỗi lần đúng một lý do | `evaluateStep failsWithEachReason` |
| TC-2.4 | 2.1 | unit | Given runner giả luôn đạt, START 100, STEP 100, MAX 300, when `findMax`, then gọi runner với 100, 200, 300; bước 1 không có lotId, bước 2–3 nhận lotId của bước 1 | `findMax stepsUpAndReusesFirstLot` |
| TC-2.5 | 2.2 | unit | Given bước 300 không đạt, then dừng sau bước 300, `maxRps` = rps của bước 200, `stopReason 'FAILED'` kèm lý do, không gọi bước 400 | `findMax stopsAtFirstFailingStep` |
| TC-2.6 | 2.2 | unit | Given mọi bước đạt, MAX 250, then chạy 100, 200 rồi dừng `MAX_RATE_REACHED` (không vượt MAX_RATE) | `findMax stopsAtMaxRate` |
| TC-2.7 | 2.3 | unit | Given bước đầu không đạt, then `maxRps null`, steps có số liệu bước đầu, `findMaxExitCode` = 1; có `maxRps` thì 0 | `findMax reportsNoCeilingWhenFirstStepFails` |
| TC-2.8 | 2.1 | unit | `checkK6Exit(0)` và `checkK6Exit(99)` không throw; `checkK6Exit(107, 'create lot failed')` throw chứa mã và stderr; runner throw thì `findMax` reject | `checkK6Exit acceptsOnlyCompletedRuns` |

### Không ảnh hưởng hệ thống

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-3.1 | 3.2 | unit | Đọc source `bench-core.mjs`: không có `import` (không phụ thuộc k6 hay Node), nên chạy được ở cả hai | `benchCore hasNoImports` |
| TC-3.2 | 3.3 | suite | Full suite pass, không test nào bị skip | task cuối |
| TC-3.3 | 3.1 | check | `git diff --stat main...` chỉ chạm `bench/`, `.claude/specs/rps-benchmark/`, README.md, CLAUDE.md | task cuối |

## Property tests

Viết bằng vòng lặp với PRNG có seed cố định trong test (không thêm thư viện), mỗi property 500 lần.

| ID | Property | Validates | Approach |
|---|---|---|---|
| TC-P1 | P-1 | 1.5 | Rate ngẫu nhiên 0.1..5000, elapsed ngẫu nhiên tăng dần: `dueCount` không giảm và `|dueCount(T) − rate·T/1000| < 1`; tổng VUS VU lệch ≤ 1% khi `RATE·DURATION ≥ 100·VUS` |
| TC-P2 | P-2 | 1.6 | Chuỗi ngẫu nhiên xen `nextAmount` / reply accepted / rejected: amount tăng ngặt và ≥ `minNextBid` gần nhất |
| TC-P3 | P-3 | 1.7, 1.8, 1.9 | Chuỗi ngẫu nhiên sent / reply (đúng, trùng, lạ, busy) / expire, cuối cùng drain: mỗi request đo được kết thúc đúng một lần, `sent = ok + rejected + errors + lost`, warmup không vào số nào |
| TC-P4 | P-4 | 2.2, 2.3 | Chuỗi đạt/không đạt ngẫu nhiên cho runner giả: `maxRps` bằng rps của bước đạt ngay trước bước không đạt đầu tiên (hoặc bước cuối), không có lần gọi nào sau bước không đạt |

## Coverage matrix
| Criterion | Test cases |
|---|---|
| 1.1 | TC-1.1, TC-1.2, TC-1.10 |
| 1.2 | TC-1.3, TC-1.4, TC-1.5, TC-1.6, TC-1.7, M-1 |
| 1.3 | TC-1.11, TC-1.12, TC-1.13, TC-1.14, M-2 |
| 1.4 | TC-1.11, M-2 |
| 1.5 | TC-1.10, TC-1.17, TC-1.18, TC-1.19, TC-P1, M-2 |
| 1.6 | TC-1.15, TC-1.20–TC-1.23, TC-P2 |
| 1.7 | TC-1.9, TC-1.15, TC-1.16, TC-1.24–TC-1.27, TC-1.31, TC-P3 |
| 1.8 | TC-1.28, TC-1.29, TC-P3 |
| 1.9 | TC-1.30, TC-P3 |
| 1.10 | TC-1.8, M-3 |
| 1.11 | TC-1.9, TC-1.32, TC-1.33, TC-1.34, M-2 |
| 2.1 | TC-2.1, TC-2.4, TC-2.8, M-4 |
| 2.2 | TC-2.2, TC-2.3, TC-2.5, TC-2.6, TC-P4 |
| 2.3 | TC-2.7, TC-P4 |
| 3.1 | TC-3.3 |
| 3.2 | TC-3.1 |
| 3.3 | TC-3.2 |

## Not automated

Vỏ k6 (`auction-mqtt.js`) và phần spawn của `find-max.mjs` cần k6, mạng (lần provision đầu) và cả stack đang chạy. Requirement 3.3 không cho test bắt buộc phụ thuộc vào những thứ đó. Kiểm bằng smoke thủ công trên `docker compose up -d` + jar server và gateway, kết quả ghi vào tasks.md:

- **M-1** (1.2): `RATE=0 k6 run bench/k6/auction-mqtt.js` → k6 dừng ở init với thông báo chứa `RATE`, EMQX dashboard không thấy client `bench-*` nào.
- **M-2** (1.3–1.5, 1.11): `RATE=100 VUS=4 DURATION=10 WARMUP=2 SUMMARY_FILE=/tmp/s.json k6 run …` → lot `bench <runId>` xuất hiện trên UI, sent đo được trong 1% của 1000, lỗi = 0, bảng tóm tắt in ra, file JSON khớp bảng. Gateway log không có `INVALID_REQUEST` hay `OWN_LOT`.
- **M-3** (1.10): chạy với `P99_SLO_MS=0.001` → `k6 run` thoát 99.
- **M-4** (2.1): `START_RATE=100 STEP=100 MAX_RATE=300 STEP_DURATION=5 node bench/k6/find-max.mjs` → 3 bước dùng chung một lot (UI chỉ có một lot `bench`), in bảng các bước và RPS bền vững tối đa.
