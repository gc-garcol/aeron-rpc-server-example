# Implementation Plan

Focused test: `node --test --test-name-pattern='<tên test>' bench/k6/test/` · Full suite: `./mvnw verify && node --test 'frontend/test/**/*.test.mjs' 'bench/k6/test/*.test.mjs'`

Definition of done for every task:
1. Its test cases were written first and seen failing for the expected reason (RED).
2. The minimal code makes them pass (GREEN), then the code is cleaned up with tests still green (REFACTOR).
3. The full suite passes. No test is skipped, disabled or weakened.

Mỗi task một commit ngắn, tiền tố `rps-benchmark/<id>: `, không có dòng co-author.

- [ ] 0. Establish the test baseline
  - Chạy full suite (lệnh cũ, chưa có `bench/`) và ghi kết quả vào test-plan.md
  - Không cần thêm thư viện: `node:test` có sẵn. Không thêm `package.json`.

- [ ] 1. Đọc và kiểm tra cấu hình
  - Tests: TC-1.1, TC-1.2, TC-1.3, TC-1.4, TC-1.5, TC-1.6, TC-1.7, TC-3.1
  - RED: viết test trong `bench/k6/test/bench-core.test.mjs`, kèm `bench/k6/lib/bench-core.mjs` chỉ có `export function parseConfig() { return {}; }`; lỗi mong đợi: assert về mặc định/thông báo lỗi sai (TC-3.1 pass ngay vì file rỗng import: ghi nhận, nó là guard cho task sau)
  - GREEN: `parseConfig` trong `bench-core.mjs`
  - REFACTOR: gom các hàm đọc số (`positiveInt`, `positiveNumber`, `rate01`) để thông báo lỗi cùng dạng
  - _Requirements: 1.1, 1.2, 3.2_

- [ ] 2. Lịch gửi open-loop
  - Tests: TC-1.17, TC-1.18, TC-1.19, TC-P1
  - RED: test trong `bench-core.test.mjs`, `schedule` stub trả `dueCount: () => 0`; lỗi mong đợi: số request đến hạn sai
  - GREEN: `schedule` trong `bench-core.mjs`
  - REFACTOR: PRNG có seed dùng chung cho các property test (helper trong file test)
  - _Requirements: 1.5_

- [ ] 3. Id, lệnh và chiến lược bid
  - Tests: TC-1.11, TC-1.12, TC-1.13, TC-1.14, TC-1.15, TC-1.16, TC-1.20, TC-1.21, TC-1.22, TC-1.23, TC-P2
  - RED: test trong `bench-core.test.mjs`, stub các hàm trả `undefined`; lỗi mong đợi: payload/amount sai
  - GREEN: `sellerId`, `bidderId`, `createLotCommand`, `lotIdFromReply`, `nextCommand`, `createBidder` trong `bench-core.mjs`
  - REFACTOR: hằng số lot benchmark (`BENCH_LOT`) dùng chung cho `createLotCommand` và `createBidder`
  - _Requirements: 1.3, 1.4, 1.6, 1.7_

- [ ] 4. Khớp reply và đếm kết quả
  - Tests: TC-1.24, TC-1.25, TC-1.26, TC-1.27, TC-1.28, TC-1.29, TC-1.30, TC-1.31, TC-P3
  - RED: test trong `bench-core.test.mjs`, `classify` / `decodeUtf8` / `createTracker` stub; lỗi mong đợi: không khớp được reply, số đếm sai
  - GREEN: `classify`, `decodeUtf8`, `createTracker` trong `bench-core.mjs` (danh sách chờ là `Map` theo thứ tự chèn, nên request cũ nhất là phần tử đầu)
  - REFACTOR: `expire` không quét toàn bộ mỗi tick (dừng ở phần tử đầu chưa hết hạn, vì thứ tự chèn = thứ tự `intendedAt`)
  - _Requirements: 1.7, 1.8, 1.9_

- [ ] 5. k6 options và tóm tắt
  - Tests: TC-1.8, TC-1.9, TC-1.10, TC-1.32, TC-1.33, TC-1.34
  - Trước RED: chụp fixture `bench/k6/test/fixtures/k6-summary.json` bằng một script k6 tạm (scratchpad, không commit) khai báo đúng các metric và threshold của `buildOptions`, `add` các mẫu đã biết, rồi `handleSummary` ghi `JSON.stringify(data)`. Số trong fixture là số test kỳ vọng.
  - RED: test trong `bench-core.test.mjs`, `buildOptions` / `buildSummary` / `formatSummary` stub; lỗi mong đợi: thiếu threshold, số tóm tắt sai
  - GREEN: ba hàm trên trong `bench-core.mjs`; danh sách mã lỗi và lý do reject là hằng số export
  - REFACTOR: none expected
  - _Requirements: 1.1, 1.5, 1.7, 1.10, 1.11_

- [ ] 6. Script k6 `auction-mqtt.js`
  - Tests: không có TC tự động mới (vỏ k6, xem test-plan "Not automated"); bằng chứng là smoke M-1, M-2, M-3 trên stack `docker compose` + jar
  - RED: chạy M-2 khi `auction-mqtt.js` mới chỉ có `setup()` tạo lot và `default` rỗng → tóm tắt có `sent 0`, cho thấy smoke bắt được việc chưa gửi tải
  - GREEN: `bench/k6/auction-mqtt.js` theo design (pragma ghim `k6/x/mqtt = 0.2.0`, `async setup()`, VU giữ kết nối dài, ticker 10 ms, `handleSummary`); không có logic ngoài lời gọi `bench-core.mjs`
  - REFACTOR: so fixture của task 5 với `data` thật của M-2: nếu k6 đổi khoá metric thì cập nhật fixture và TC-1.32, báo user
  - _Requirements: 1.1–1.11_

- [ ] 7. Tìm trần RPS
  - Tests: TC-2.1, TC-2.2, TC-2.3, TC-2.4, TC-2.5, TC-2.6, TC-2.7, TC-2.8, TC-P4
  - RED: test trong `bench/k6/test/find-max.test.mjs` với runner giả; stub `parseFindMaxConfig`, `evaluateStep`, `findMax`, `checkK6Exit`, `findMaxExitCode` trong `bench-core.mjs`; lỗi mong đợi: không gọi runner / sai bước dừng
  - GREEN: các hàm trên trong `bench-core.mjs`; `bench/k6/find-max.mjs` chỉ đọc env, `spawnSync('k6', …)` mỗi bước với `SUMMARY_FILE` tạm, in bảng, `process.exit(findMaxExitCode(result))`; lỗi `checkK6Exit` → exit 2
  - REFACTOR: none expected; xác nhận bằng smoke M-4
  - _Requirements: 2.1, 2.2, 2.3_

- [ ] 8. Final verification
  - Tests: TC-3.2, TC-3.3
  - Full suite (lệnh mới có `bench/k6/test`), không test nào skip; mọi TC trong test-plan.md ứng với một test đang pass; M-1..M-4 đã ghi kết quả
  - README: mục "Benchmark" (lệnh chạy, biến môi trường, `find-max.mjs`, lần đầu k6 cần mạng để provision `k6/x/mqtt`); lệnh full suite trong README và CLAUDE.md thêm `'bench/k6/test/*.test.mjs'`
  - `git diff --stat` từ commit trước task 0 chỉ chạm `bench/`, `.claude/specs/rps-benchmark/`, README.md, CLAUDE.md
  - _Requirements: 3.1, 3.3_
