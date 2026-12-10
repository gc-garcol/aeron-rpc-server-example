# Implementation Plan

Focused test:
- Unit: `./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false`
- IT: `./mvnw -q -pl auction-e2e -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=AuctionE2EIT`
- FE: `node --test 'frontend/test/**/*.test.mjs'`

Full suite: `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'`

Definition of done for every task:
1. Its test cases were written first and seen failing for the expected reason (RED).
2. The minimal code makes them pass (GREEN), then the code is cleaned up with tests still green (REFACTOR).
3. The full suite passes. No test is skipped, disabled or weakened.

Mỗi task một commit ngắn, không có dòng co-author (CLAUDE.md).

- [x] 0. Establish the test baseline
  - Chạy full suite (Docker đang chạy cho Testcontainers), ghi kết quả vào mục Baseline của test-plan.md.
  - Không cần thêm dependency: JUnit, AssertJ, Awaitility, Testcontainers, `node --test` đã có.
  - Done: full suite Java 408 pass, FE 17 pass, 0 skipped (cần `clean` vì class file hỏng trong `target/`)

- [x] 1. Giao thức: message tạo lot và giới hạn dùng chung
  - Tests: TC-1.1, TC-1.2, TC-1.3, TC-1.4, TC-1.5
  - RED: thêm test vào `auction-protocol/src/test/java/com/example/auction/protocol/CodecRoundTripTest.java` và tạo `LotLimitsTest.java`. Lỗi mong đợi: không compile được vì `CreateLotRequestEncoder`, `LotOpenedEncoder`, `RejectReason.OWN_LOT`, `LotSnapshotEncoder.LotsEncoder#sellerId` và `LotLimits` chưa tồn tại (codec là code sinh ra, nên "class không tồn tại" được tính là RED, như task 1 của spec gốc).
  - GREEN: `auction-schema.xml` (version 1, `OWN_LOT`, `LotRejectReason`, seller trong snapshot, message 9–12); `auction-protocol/src/main/java/com/example/auction/protocol/LotLimits.java`.
  - REFACTOR: phần dùng `RejectReason.values()` ở Server/Gateway vẫn compile được (thêm giá trị enum không phá switch hiện có); không đổi hành vi.
  - _Requirements: 1.1–1.5, 2.1, 2.4, 2.7, 2.8, 3.1_
  - Done: TC-1.1, TC-1.2 không compile (codec chưa sinh) → pass sau khi đổi schema; TC-1.3–1.5 fail trên assertion với stub `LotLimits` trả false → pass; full suite Java 413, FE 17 pass, 0 skipped

- [x] 2. Server: tạo lot trong `AuctionBook`
- [x] 2.1 Tạo lot hợp lệ, cấp id, snapshot
  - Tests: TC-2.1, TC-2.2, TC-2.3, TC-2.13, TC-P1
  - RED: `AuctionBookTest`, `AuctionBookPropertyTest`. Lỗi mong đợi: không compile được vì `AuctionBook#createLot`, `CreateOutcome`, `LotView#sellerId` chưa có.
  - GREEN: `LotSpec` + `LotView` thêm seller (giữ constructor 5 tham số); `CreateOutcome`; `AuctionBook#createLot` với `nextLotId`.
  - REFACTOR: generator chung cho chuỗi thao tác ngẫu nhiên trong property test, để task 2.2–3 dùng lại.
  - _Requirements: 2.1, 2.2, 2.8_
  - Done: TC-2.1, 2.2, 2.3, 2.13, TC-P1 (20 seed) fail trên assertion/NPE với stub `createLot` trả null → pass; full suite Java 437, FE 17 pass, 0 skipped
- [x] 2.2 Từ chối lot sai và giới hạn số lot đang mở
  - Tests: TC-2.4, TC-2.5, TC-2.6, TC-2.7, TC-2.8, TC-P2, TC-P3
  - RED: lỗi mong đợi: `createLot` trả `Created` cho input sai và khi vượt giới hạn (assertion fail); constructor 4 tham số chưa có (compile).
  - GREEN: `LotRejectReason`; kiểm tra bằng `LotLimits`; constructor `AuctionBook(specs, start, antiSniping, maxOpenLots)`; đếm lot `isOpenAt(now)`; `Math.addExact` cho id.
  - _Requirements: 2.2, 2.4, 2.5_
  - Done: TC-2.4, 2.5, 2.7, 2.8, TC-P2, TC-P3 fail trên assertion (createLot chấp nhận mọi thứ) → pass; TC-2.6 pass ngay (input hợp lệ đã được nhận từ 2.1, giữ biên); `nextLotId` là long để không tràn; full suite Java 492, FE 17 pass, 0 skipped

- [x] 3. Server: luật đấu giá trên lot mới và `OWN_LOT`
  - Tests: TC-2.9, TC-2.10, TC-2.11, TC-2.12, TC-P4, TC-P5
  - RED: `AuctionBookTest`, `AuctionBookPropertyTest`. Lỗi mong đợi: TC-2.10 và TC-P4 fail vì seller được chấp nhận bid (lot có leader = seller); `RejectReason.OWN_LOT` của domain chưa có (compile). TC-2.9, TC-2.11, TC-2.12, TC-P5 có thể pass ngay vì `Lot` dùng chung: ghi rõ điều đó trong evidence, chúng giữ hành vi không bị phá.
  - GREEN: `RejectReason.OWN_LOT`; `Lot#isSoldBy`; kiểm tra trong `placeBid` sau `LOT_CLOSED`.
  - _Requirements: 2.6, 2.7_
  - Done: TC-2.10, TC-P4 fail (seller được nhận bid / dẫn đầu lot của mình) → pass; TC-2.9, 2.11, 2.12, TC-P5 pass ngay nhờ `Lot` dùng chung (giữ hành vi); full suite Java 536, FE 17 pass, 0 skipped

- [x] 4. Server: cấu hình `maxOpenLots`
  - Tests: TC-5.3, TC-5.4
  - RED: `ServerConfigTest`. Lỗi mong đợi: `ServerConfig#maxOpenLots` chưa có (compile).
  - GREEN: `ServerConfig` đọc `AUCTION_MAX_OPEN_LOTS` (mặc định 50, > 0); `ServerRuntime` truyền vào `AuctionBook`.
  - _Requirements: 5.3_
  - Done: TC-5.3, TC-5.4 fail trên assertion (field cố định 50, không kiểm tra) → pass; property là `auction.max.open.lots` theo `Settings` (đã sửa spec); Helm thêm `server.maxOpenLots`; full suite Java 539, FE 17 pass, 0 skipped

- [x] 5. Server: xử lý `CreateLotRequest` trên transport
  - Tests: TC-2.14, TC-2.15, TC-2.16, TC-2.17, TC-2.18
  - RED: `ServerMessageHandlerTest`. Lỗi mong đợi: handler log "ignoring unknown templateId 9" nên sink không nhận gì (assertion fail); snapshot không có seller (giá trị rỗng).
  - GREEN: `ServerMessageHandler`: decode `CreateLotRequest`, gửi `LotCreated` + `LotOpened` hoặc `LotRejected`; snapshot ghi seller.
  - REFACTOR: tách hàm encode lot dùng chung nếu snapshot và `LotOpened` lặp code.
  - _Requirements: 2.1, 2.3, 2.4, 2.5, 2.6, 2.7, 2.8_
  - Done: TC-2.14–2.17 fail ("ignoring unknown templateId 9", snapshot thiếu seller) → pass; TC-2.18 cũng fail trước GREEN (không có lot để đóng); e2e bắt được lỗi decode snapshot ở Gateway → `GatewayAdapter` đọc bỏ qua seller; sửa 2 test decode/encode thiếu var data (xem test-plan); full suite Java 544, FE 17 pass, 0 skipped

- [x] 6. Gateway: parse, kiểm tra và gửi `CREATE_LOT` tới Server
  - Tests: TC-1.6, TC-1.7, TC-1.8, TC-1.9, TC-1.10, TC-1.11, TC-1.12, TC-1.13, TC-1.16
  - RED: `FeCommandParserTest`, `GatewayBridgeTest`. Lỗi mong đợi: `FeCommand.CreateLot` chưa có (compile); sau khi thêm record, parse ném "unknown type 'CREATE_LOT'" nên TC-1.12 nhận `ERROR INVALID_REQUEST` thay vì sink nhận `CreateLotRequest`.
  - GREEN: `FeCommand.CreateLot`; case `CREATE_LOT` trong `FeCommandParser` dùng `LotLimits`; `RequestEncoder#createLot`; nhánh `CreateLot` trong `GatewayBridge#onCommand` (switch trên sealed interface buộc phải thêm cùng lúc với record).
  - Ghi chú: TC-1.13 và TC-1.16 đi qua luồng lỗi chung có sẵn, nên sẽ pass ngay khi parse và nhánh encode tồn tại; chúng nằm ở đây để khoá hành vi đó cho `CREATE_LOT`.
  - REFACTOR: tách `displayName(root, field, requestId)` cho `bidderName`/`sellerName`.
  - _Requirements: 1.1–1.5, 1.8_
  - Done: TC-1.6–1.11, TC-1.12, TC-1.16 fail ("unknown type 'CREATE_LOT'" → INVALID_REQUEST) → pass; TC-1.13 pass ngay qua luồng lỗi chung (như ghi chú); tách `displayName`; full suite Java 567, FE 17 pass, 0 skipped

- [x] 7. Gateway: decode message mới và JSON cho FE
  - Tests: TC-3.2, TC-3.3, TC-3.4, TC-3.5
  - RED: `ReplyJsonTest`, `GatewayAdapterTest`. Lỗi mong đợi: `ReplyJson#lotOpened/lotCreated/lotRejected`, `ServerMessageListener#onLotCreated/...` và `LotState#sellerId` chưa có (compile); adapter bỏ qua template 10–12.
  - GREEN: `LotState` thêm seller; `ServerMessageListener` thêm 3 hàm; `GatewayAdapter` decode; `ReplyJson` thêm 3 payload và `writeLot` dùng chung với snapshot. `GatewayBridge` cài 3 hàm mới rỗng để compile; task 8 làm thật.
  - _Requirements: 1.6, 1.7, 2.8, 3.1_
  - Done: TC-3.2–3.5 không compile → stub: fail trên assertion ("ignoring unknown templateId 10/11/12", JSON `{}`) → pass; `writeLot` dùng chung cho snapshot và LOT_OPENED; bỏ đoạn skip seller tạm của task 5; full suite Java 571, FE 17 pass, 0 skipped

- [x] 8. Gateway: trả kết quả tạo lot và broadcast `LOT_OPENED`
  - Tests: TC-1.14, TC-1.15, TC-1.17, TC-3.1
  - RED: `GatewayBridgeTest`. Lỗi mong đợi: không có gì được publish lên reply topic cho `LOT_CREATED`/`LOT_REJECTED` và lên `auction/events` cho `LOT_OPENED` (các hàm còn rỗng từ task 7). Phần "reply muộn bị bỏ qua" của TC-1.17 pass sẵn với hàm rỗng; phần `TIMEOUT` pass nhờ luồng chung, nên TC-1.17 chỉ thật sự có ý nghĩa sau GREEN (khi `onLotCreated` có publish).
  - GREEN: `GatewayBridge#onLotCreated`/`onLotRejected` qua `complete(correlationId)` → `auction/reply/{bidderId}`; `onLotOpened` → `EVENTS_TOPIC`.
  - _Requirements: 1.6, 1.7, 1.8, 3.1_
  - Done: TC-1.14, 1.15, TC-3.1 fail (không publish gì) → pass; TC-1.17 pass cả trước GREEN như dự kiến, nay có ý nghĩa vì `onLotCreated`/`onLotRejected` có publish; full suite Java 575, FE 17 pass, 0 skipped

- [ ] 9. FE: lot mới trong state, form đăng lot, lot của mình
- [x] 9.1 Logic thuần
  - Tests: TC-3.6, TC-3.7, TC-P6, TC-4.1, TC-4.2, TC-4.3, TC-4.4, TC-4.5, TC-4.6
  - RED: `frontend/test/auction-state.test.mjs`. Lỗi mong đợi: import `defaultNewLot`, `validateNewLot`, `createLotCommand`, `createReplyOutcome`, `isOwnLot`, `DURATION_PRESETS` là `undefined` (TypeError); `applyEvent` LOT_OPENED trả state không đổi; `errorMessage` trả câu mặc định.
  - GREEN: `frontend/js/auction-state.js`.
  - _Requirements: 3.2, 3.3, 4.1–4.6_
  - Done: TC-3.6, TC-4.1–4.6 fail (TypeError: hàm chưa export, LOT_OPENED bị bỏ qua, errorMessage trả câu mặc định) → pass; TC-3.7, TC-P6 pass ngay (applyEvent cũ bỏ qua LOT_OPENED, hiển nhiên idempotent), có ý nghĩa sau GREEN; test dùng namespace import lúc RED vì thiếu named export là SyntaxError cả file; full suite Java 575, FE 26 pass, 0 skipped
- [ ] 9.2 Wiring UI
  - Tests: không có test tự động (xem "Not automated" trong test-plan.md); chỉ dùng hàm của 9.1.
  - GREEN: `frontend/index.html` (nút "New lot", `<dialog id="new-lot">`), `frontend/js/app.js` (submit, `pendingCreateId`, `onReply`, `LOT_OPENED` flash, "Your lot" + disable bid), CSS trong file style hiện có.
  - Kiểm tra thủ công theo test-plan.md trên hệ thống chạy local; ghi kết quả vào evidence.
  - _Requirements: 4.1, 4.3, 4.4, 4.5, 4.6_
  - Đang chờ: code xong; kiểm tra ở mức MQTT trên stack local (EMQX + server + gateway, `AUCTION_MAX_OPEN_LOTS=5`) đúng: A nhận LOT_CREATED, B nhận LOT_OPENED, B bid được, A bid lot của mình → OWN_LOT, lot sai → INVALID_REQUEST, lot thứ 6 → TOO_MANY_LOTS, snapshot có seller. Chưa kiểm tra DOM (extension Chrome không kết nối): cần người dùng mở 2 tab xác nhận dialog, lỗi field, khoá nút, "Your lot".

- [x] 10. E2E: tạo lot, broadcast và bid trên toàn hệ thống
  - Tests: TC-5.2
  - RED: viết `AuctionE2EIT#createdLotIsBroadcastAndOpenToOtherBidders` trong `auction-e2e/src/test/java/com/example/auction/e2e/AuctionE2EIT.java`. Vì task 1–8 đã phủ từng phần, test có thể pass ngay: khi đó ghi trong evidence rằng đây là test tích hợp xác nhận (không có RED), giống `AuctionE2EIT` của spec gốc. Nếu fail, lý do fail là lỗi tích hợp thật và được sửa ở GREEN.
  - GREEN: chỉ khi cần (ví dụ `ServerRuntime` chưa truyền `maxOpenLots`, lệch schema version).
  - _Requirements: 5.2, 1.1, 1.6, 2.1, 2.7, 3.1_
  - Done: TC-5.2 pass ngay (không có RED, như dự kiến: task 1–8 đã phủ từng phần); làm `newClientReceivesSnapshot` fail vì đếm cứng 3 lot trên server dùng chung → sửa thành kiểm 3 lot cấu hình đứng đầu (ghi trong test-plan); full suite Java 576, FE 26 pass, 0 skipped

- [x] 11. Final verification
  - Tests: TC-5.1
  - Full suite `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'`; mọi TC trong test-plan.md có test pass tương ứng (đối chiếu tên method).
  - Cập nhật bảng cấu hình/JSON trong `README.md` và CLAUDE.md (`CREATE_LOT`, `AUCTION_MAX_OPEN_LOTS`), bỏ "tạo lot từ FE" khỏi mục ngoài phạm vi của README nếu có.
  - _Requirements: 5.1_
  - Done: full suite Java 576 (protocol 64, server 370, gateway 130 + 3 IT, e2e 9 IT), FE 26 pass, 0 skipped; mọi TC trong test-plan có test cùng tên; README + CLAUDE.md cập nhật; 9.2 còn chờ kiểm tra DOM thủ công
