# Test Plan

## Test environment
- Stack: Java 25, Maven Wrapper, JUnit 6 (Jupiter), AssertJ, Awaitility, Testcontainers (EMQX), codec SBE sinh khi build; FE: Node 24 `node --test` + `node:assert`. Không dùng Mockito: fake `MessageSink`, `MqttPort`, `EpochClock` như test hiện có. Property test = seeded `@ParameterizedTest` (như `AuctionBookPropertyTest`).
- Focused test:
  - Unit: `./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false`
  - IT: `./mvnw -q -pl auction-e2e -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=AuctionE2EIT`
  - FE: `node --test 'frontend/test/**/*.test.mjs'`
- Full suite: `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'` (cần Docker cho Testcontainers)
- Baseline (2026-12-10, `./mvnw clean verify` + node): Java 408 pass (protocol 59, server 239, gateway 99 unit + 3 IT, e2e 8 IT), FE 17 pass, 0 skipped. Lần chạy đầu không `clean` lỗi `ClassFormatError` do class file hỏng trong `target/`; `clean` sửa được.

## Test cases

### auction-protocol

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-1.1 | 1.1, 2.1, 3.1 | unit | Given `CreateLotRequest`, `LotCreated`, `LotRejected`, `LotOpened` với tên/seller tiếng Việt, when encode rồi decode, then mọi field giữ nguyên | `CodecRoundTripTest#roundTripsCreateLotMessagesWithVietnameseText` |
| TC-1.2 | 2.7, 2.8 | unit | Given `BidRejected` với `OWN_LOT` và snapshot có `sellerId`/`sellerName`, when round-trip, then giữ nguyên | `CodecRoundTripTest#roundTripsOwnLotReasonAndSnapshotSeller` |
| TC-1.3 | 1.2, 2.4 | unit | Tên 1 và 64 code point (có dấu tiếng Việt, emoji) hợp lệ; rỗng, toàn khoảng trắng, 65 code point không hợp lệ | `LotLimitsTest#nameIsValidFromOneToSixtyFourCodePoints` |
| TC-1.4 | 1.3, 2.4 | unit | Giá 1 và 10^15 hợp lệ; 0, -1, 10^15+1 không hợp lệ | `LotLimitsTest#priceIsValidFromOneToTenPowFifteen` |
| TC-1.5 | 1.4, 2.4 | unit | Thời lượng 10 và 86400 giây hợp lệ; 9, 86401, 0 không hợp lệ | `LotLimitsTest#durationIsValidFromTenSecondsToOneDay` |

### auction-server

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-2.1 | 2.1 | unit | Given book với lot 1..3, when `createLot("Đồng hồ", 1_000_000, 50_000, 300_000, "s1", "An", now)`, then `Created` với lot OPEN, `currentPrice` = 1_000_000, không leader, `endsAtMs` = now + 300_000, seller = s1/An | `AuctionBookTest#createdLotIsOpenAtStartingPriceAndEndsAfterDuration` |
| TC-2.2 | 2.2 | unit | Given lot cấu hình id 7 và 3, when tạo 2 lot, then id = 8 rồi 9 | `AuctionBookTest#createdLotIdIsAboveEveryConfiguredId` |
| TC-2.3 | 2.2 | unit | Given lot tạo mới id 8 đã CLOSED, when tạo tiếp, then id = 9 (không dùng lại) | `AuctionBookTest#closedLotIdsAreNeverReused` |
| TC-2.4 | 2.2, 2.5 | unit | Given lot cấu hình id `Integer.MAX_VALUE`, when tạo lot, then `Rejected TOO_MANY_LOTS`, snapshot không đổi | `AuctionBookTest#rejectsCreateWhenNoLotIdIsLeft` |
| TC-2.5 | 2.4 | unit | Param: tên rỗng/65 code point, giá 0, bước giá 0, giá 10^15+1, thời lượng 9_999 / 86_400_001 / 10_500 ms → `Rejected INVALID_LOT`, snapshot không đổi | `AuctionBookTest#rejectsInvalidLotWithoutCreatingIt` |
| TC-2.6 | 2.4 | unit | Thời lượng 10_000 và 86_400_000 ms → `Created` | `AuctionBookTest#acceptsDurationBoundaries` |
| TC-2.7 | 2.5 | unit | Given `maxOpenLots` = 4 và 3 lot cấu hình OPEN, when tạo 2 lot, then lần 1 `Created`, lần 2 `Rejected TOO_MANY_LOTS` | `AuctionBookTest#rejectsCreateWhenOpenLotLimitReached` |
| TC-2.8 | 2.5 | unit | Given đủ giới hạn, when 1 lot hết giờ (dù timer chưa đóng) hoặc đã CLOSED, then tạo lot mới được | `AuctionBookTest#expiredAndClosedLotsDoNotCountTowardsLimit` |
| TC-2.9 | 2.6 | unit | Given lot tạo mới, when bid đúng mức tối thiểu, bid thấp, bid trong cửa sổ anti-sniping, rồi hết giờ, then lần lượt Accepted, `BID_TOO_LOW`, endsAt được dời, `closeExpired` trả lot đúng một lần | `AuctionBookTest#createdLotFollowsBiddingRulesAndClosesOnce` |
| TC-2.10 | 2.7 | unit | Given lot do s1 tạo, when s1 bid hợp lệ về số tiền, then `Rejected OWN_LOT` với `minNextBid`, lot không đổi | `AuctionBookTest#sellerCannotBidOnOwnLot` |
| TC-2.11 | 2.7 | unit | Given lot do s1 tạo, when s1 bid vào lot cấu hình và s2 bid vào lot của s1, then cả hai Accepted | `AuctionBookTest#sellerCanBidOnOtherLotsAndOthersOnSellersLot` |
| TC-2.12 | 2.7 | unit | Given lot do s1 tạo đã CLOSED, when s1 bid, then `LOT_CLOSED` (thứ tự kiểm tra giữ nguyên) | `AuctionBookTest#closedCheckComesBeforeOwnLot` |
| TC-2.13 | 2.8 | unit | Given 3 lot cấu hình + 1 lot tạo mới, when `snapshot()`, then 4 lot theo thứ tự tạo, lot cấu hình có seller rỗng | `AuctionBookTest#snapshotListsCreatedLotAfterConfiguredOnesWithSeller` |
| TC-2.14 | 2.1, 2.3 | unit | Given return channel, when nhận `CreateLotRequest` hợp lệ, then sink nhận `LotCreated` (đúng correlation, lotId, endsAt theo clock inject) rồi `LotOpened` đủ field | `ServerMessageHandlerTest#createLotSendsLotCreatedThenLotOpened` |
| TC-2.15 | 2.4, 2.5 | unit | Given request sai (giá 0), when nhận, then sink chỉ nhận một `LotRejected INVALID_LOT` | `ServerMessageHandlerTest#rejectedCreateSendsOnlyLotRejected` |
| TC-2.16 | 2.8 | unit | Given một lot vừa tạo, when `SnapshotRequest`, then `LotSnapshot` có lot đó với seller | `ServerMessageHandlerTest#snapshotIncludesCreatedLotWithSeller` |
| TC-2.17 | 2.7 | unit | Given lot do s1 tạo, when s1 gửi `PlaceBidRequest`, then `BidRejected` với `OWN_LOT`, không có `LotUpdated` | `ServerMessageHandlerTest#ownLotBidIsRejectedWithOwnLotReason` |
| TC-2.18 | 2.6 | unit | Given lot tạo với 10 giây, when clock +10 s và `onTimer()`, then `LotClosed` một lần; `onTimer()` lần nữa không gửi gì | `ServerMessageHandlerTest#createdLotClosesOnceViaTimer` |

### Cấu hình (Server)

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-5.3 | 5.3 | unit | Không cấu hình → `maxOpenLots` = 50; env `AUCTION_MAX_OPEN_LOTS=7` → 7; property `auction.max.open.lots=9` thắng env | `ServerConfigTest#readsMaxOpenLotsWithDefaultEnvAndPropertyOverride` |
| TC-5.4 | 5.3 | unit | `AUCTION_MAX_OPEN_LOTS` = 0 hoặc -1 → `IllegalArgumentException` nêu tên key | `ServerConfigTest#rejectsNonPositiveMaxOpenLots` |

### auction-gateway

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-1.6 | 1.1 | unit | Given JSON `CREATE_LOT` hợp lệ với tên có khoảng trắng hai đầu, when parse, then `CreateLot` với tên đã strip, đúng số và `sellerName` | `FeCommandParserTest#parsesCreateLot` |
| TC-1.7 | 1.2 | unit | Param: `name` thiếu, không phải chuỗi, `"   "`, 65 code point → `ValidationException` có `requestId` | `FeCommandParserTest#rejectsInvalidLotName` |
| TC-1.8 | 1.3 | unit | Param: `startingPrice`/`minIncrement` = 0, -5, 10^15+1, 1.5, `"100"`, thiếu → `ValidationException` | `FeCommandParserTest#rejectsInvalidLotPrices` |
| TC-1.9 | 1.4 | unit | Param: `durationSeconds` = 9, 86401, 30.5, `"60"`, thiếu → `ValidationException` | `FeCommandParserTest#rejectsInvalidLotDuration` |
| TC-1.10 | 1.3, 1.4 | unit | Giá 1 và 10^15, thời lượng 10 và 86400 → parse thành công | `FeCommandParserTest#acceptsLotBoundaryValues` |
| TC-1.11 | 1.5 | unit | Param: `sellerName` thiếu, `""`, 33 code point → `ValidationException` | `FeCommandParserTest#rejectsInvalidSellerName` |
| TC-1.12 | 1.1 | unit | Given server ready, when `CREATE_LOT` hợp lệ, then sink nhận `CreateLotRequest` với correlation mới, `durationMs` = giây × 1000, `sellerId` = bidderId trong topic | `GatewayBridgeTest#encodesCreateLotAsSbeWithFreshCorrelation` |
| TC-1.13 | 1.2–1.5 | unit | Given `CREATE_LOT` sai giá, when xử lý, then reply `ERROR INVALID_REQUEST` với `requestId`, sink không nhận gì | `GatewayBridgeTest#invalidCreateLotRepliesInvalidRequestWithoutContactingServer` |
| TC-1.14 | 1.6 | unit | Given request đang chờ, when `onLotCreated`, then `auction/reply/{seller}` nhận `LOT_CREATED` với `requestId`, `lotId`, `endsAt` | `GatewayBridgeTest#publishesLotCreatedToSellerReplyTopic` |
| TC-1.15 | 1.7 | unit | Given request đang chờ, when `onLotRejected("TOO_MANY_LOTS")`, then `LOT_REJECTED` với reason trên reply topic | `GatewayBridgeTest#publishesLotRejectedWithReason` |
| TC-1.16 | 1.8 | unit | Given server chưa ready, when `CREATE_LOT`, then `ERROR SERVER_UNAVAILABLE` | `GatewayBridgeTest#createLotRepliesServerUnavailableWhenNotReady` |
| TC-1.17 | 1.8 | unit | Given `CREATE_LOT` đã gửi, when quá timeout và `onTimer()`, then `ERROR TIMEOUT`; `onLotCreated` muộn không publish gì | `GatewayBridgeTest#createLotTimesOutAndIgnoresLateReply` |
| TC-3.1 | 3.1 | unit | When `onLotOpened(lot)`, then `auction/events` nhận `LOT_OPENED` | `GatewayBridgeTest#publishesLotOpenedToEventsTopic` |
| TC-3.2 | 3.1 | unit | `ReplyJson.lotOpened` có đúng tập field của một lot trong `snapshot` cộng `type`; giá trị `currentPrice`=`minNextBid`=`startingPrice`, `status`=OPEN, `bidCount`=0 | `ReplyJsonTest#lotOpenedHasSnapshotLotFieldsPlusSeller` |
| TC-3.3 | 1.6, 1.7, 2.8 | unit | JSON `LOT_CREATED`, `LOT_REJECTED` đúng field; lot trong `SNAPSHOT` có `sellerId`, `sellerName` | `ReplyJsonTest#lotCreatedLotRejectedAndSnapshotSellerJson` |
| TC-3.4 | 1.6, 1.7, 3.1 | unit | Given `LotCreated`, `LotRejected`, `LotOpened` SBE, when adapter xử lý, then listener nhận đúng giá trị; `LotOpened` → `LotState` OPEN, bidCount 0 | `GatewayAdapterTest#decodesCreateLotResponsesAndLotOpened` |
| TC-3.5 | 2.8 | unit | Given snapshot SBE có seller, when adapter decode, then `LotState.sellerId/sellerName` đúng | `GatewayAdapterTest#decodesSnapshotSeller` |

### FE (`frontend/test/auction-state.test.mjs`)

| ID | Req | Level | Given / When / Then | Test |
|---|---|---|---|---|
| TC-3.6 | 3.2 | unit | Given state có lot 1, 2, when `LOT_OPENED` lot 9, then lot 9 có trong `lots`, `order` = [1, 2, 9], feed đầu là `kind: 'opened'` có tên seller và tên lot | `applyEvent LOT_OPENED appends lot and feed entry` |
| TC-3.7 | 3.3 | unit | Given state đã có lot 9 (từ snapshot), when `LOT_OPENED` lot 9, then trả về cùng tham chiếu state | `applyEvent LOT_OPENED ignores a lot already known` |
| TC-4.1 | 4.1 | unit | `defaultNewLot()` có tên rỗng và các số hợp lệ; `validateNewLot({...defaultNewLot(), name: 'Vase'})` → `{}`; `DURATION_PRESETS` đều hợp lệ | `defaultNewLot and presets are valid` |
| TC-4.2 | 4.2 | unit | Mỗi field sai (tên rỗng/65 ký tự, giá 0 / 1.5 / 10^15+1, bước giá 0, thời lượng 9 / 86401) → lỗi đúng key; biên 1, 10^15, 10, 86400 → không lỗi | `validateNewLot flags each invalid field` |
| TC-4.3 | 4.3 | unit | `createLotCommand(form, identity)` → `{type: 'CREATE_LOT', name (đã trim), startingPrice, minIncrement, durationSeconds, sellerName: identity.name}`, không có `requestId` | `createLotCommand builds the CREATE_LOT payload` |
| TC-4.4 | 4.4, 4.5 | unit | `createReplyOutcome`: `LOT_CREATED` cùng id → `'created'`; `LOT_REJECTED` hoặc `ERROR` cùng id → `'failed'`; id khác, không có pending, hoặc `BID_ACCEPTED` → `null` | `createReplyOutcome routes replies of the pending create` |
| TC-4.5 | 4.5, 4.6 | unit | `errorMessage` cho `INVALID_LOT`, `TOO_MANY_LOTS`, `OWN_LOT` trả câu riêng (khác thông báo mặc định) | `errorMessage maps lot creation codes` |
| TC-4.6 | 4.6 | unit | `isOwnLot`: true khi `sellerId` = bidderId; false với lot cấu hình (`sellerId` rỗng, kể cả bidderId rỗng) và lot người khác | `isOwnLot matches only the seller` |

### E2E

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-5.2 | 5.2, 1.1, 1.6, 2.1, 3.1 | e2e | Given Server + Gateway + EMQX, tab A gửi `CREATE_LOT`, then A nhận `LOT_CREATED`, tab B nhận `LOT_OPENED` cùng `lotId`; B bid `startingPrice` → `BID_ACCEPTED`; A bid → `BID_REJECTED OWN_LOT` | `AuctionE2EIT#createdLotIsBroadcastAndOpenToOtherBidders` |
| TC-5.1 | 5.1 | e2e | Full suite pass, không test nào bị skip/sửa yếu đi | full suite command |

## Property tests

| ID | Property | Validates | Approach |
|---|---|---|---|
| TC-P1 | P-1 | 2.2 | `AuctionBookPropertyTest#createdLotIdsAreUniqueIncreasingAndAboveConfigured`: 20 seed, chuỗi ngẫu nhiên create (hợp lệ/sai), bid, tiến clock, closeExpired; gom id của mọi `Created` |
| TC-P2 | P-2 | 2.4, 2.5 | `#rejectedCreatesNeverChangeState`: so `snapshot()` trước/sau mỗi `Rejected` |
| TC-P3 | P-3 | 2.5 | `#openLotsNeverExceedLimitAfterCreate`: `maxOpenLots` ngẫu nhiên 1..6; sau mỗi `Created` đếm lot OPEN chưa hết giờ |
| TC-P4 | P-4 | 2.7 | `#sellerNeverLeadsOwnLot`: bidder chọn ngẫu nhiên trong tập gồm cả seller; sau mỗi bước kiểm mọi lot |
| TC-P5 | P-5 | 2.6 | `#everyLotIncludingCreatedClosesExactlyOnce`: như `everyLotClosesExactlyOnce` nhưng có create xen giữa; mỗi id xuất hiện đúng một lần trong các lần `closeExpired`, sau `endsAtMs` |
| TC-P6 | P-6 | 3.2, 3.3 | FE `applyEvent LOT_OPENED is idempotent`: 50 lot ngẫu nhiên (PRNG có seed), áp dụng 1 lần và 2 lần cho `lots`/`order` bằng nhau (`deepStrictEqual`) |

## Coverage matrix

| Criterion | Test cases |
|---|---|
| 1.1 | TC-1.1, TC-1.6, TC-1.12, TC-5.2 |
| 1.2 | TC-1.3, TC-1.7, TC-1.13 |
| 1.3 | TC-1.4, TC-1.8, TC-1.10, TC-1.13 |
| 1.4 | TC-1.5, TC-1.9, TC-1.10, TC-1.13 |
| 1.5 | TC-1.11, TC-1.13 |
| 1.6 | TC-1.14, TC-3.3, TC-3.4, TC-5.2 |
| 1.7 | TC-1.15, TC-3.3, TC-3.4 |
| 1.8 | TC-1.16, TC-1.17 |
| 2.1 | TC-1.1, TC-2.1, TC-2.14, TC-5.2 |
| 2.2 | TC-2.2, TC-2.3, TC-2.4, TC-P1 |
| 2.3 | TC-2.14 |
| 2.4 | TC-1.3, TC-1.4, TC-1.5, TC-2.5, TC-2.6, TC-2.15, TC-P2 |
| 2.5 | TC-2.4, TC-2.7, TC-2.8, TC-2.15, TC-P2, TC-P3 |
| 2.6 | TC-2.9, TC-2.18, TC-P5 |
| 2.7 | TC-1.2, TC-2.10, TC-2.11, TC-2.12, TC-2.17, TC-P4, TC-5.2 |
| 2.8 | TC-1.2, TC-2.13, TC-2.16, TC-3.3, TC-3.5 |
| 3.1 | TC-1.1, TC-3.1, TC-3.2, TC-3.4, TC-5.2 |
| 3.2 | TC-3.6, TC-P6 |
| 3.3 | TC-3.7, TC-P6 |
| 4.1 | TC-4.1 (+ thủ công) |
| 4.2 | TC-4.2 |
| 4.3 | TC-4.3 (+ thủ công) |
| 4.4 | TC-4.4 (+ thủ công) |
| 4.5 | TC-4.4, TC-4.5 (+ thủ công) |
| 4.6 | TC-4.5, TC-4.6 (+ thủ công) |
| 5.1 | TC-5.1 |
| 5.2 | TC-5.2 |
| 5.3 | TC-5.3, TC-5.4 |

## Corrections during execution

- TC-5.3 (task 4): tên property là `auction.max.open.lots`, không phải `auction.maxOpenLots`. `Settings.propertyName` suy ra tên property từ tên env (`AUCTION_MAX_OPEN_LOTS` → `auction.max.open.lots`), và req 5.3 yêu cầu theo quy ước hiện có.
- Task 5: `ServerMessageHandlerTest#snapshotRequestRepliesWithAllLots` và fixture của `GatewayAdapterTest#decodesEveryServerMessageToListener` được sửa để đọc/ghi thêm `sellerId`/`sellerName`. SBE bắt buộc đọc/ghi đủ var data của mỗi phần tử group theo thứ tự; nếu thiếu, phần tử kế tiếp bị decode lệch (`Unknown value: 192`). Ý định của hai test giữ nguyên. Cùng lỗi đó làm `AeronRpcIT`/`AuctionE2EIT` fail (`SNAPSHOT` → `ERROR`), nên task 5 cho `GatewayAdapter` đọc bỏ qua hai field seller; task 7 ánh xạ chúng vào `LotState`.
- Task 10: `AuctionE2EIT#newClientReceivesSnapshot` kiểm `lots` có đúng 3 phần tử; các test trong class dùng chung một server, nên sau TC-5.2 snapshot có thêm lot vừa tạo (thứ tự chạy test không cố định). Đổi thành: snapshot bắt đầu bằng 3 lot cấu hình theo thứ tự.

## Not automated

- Wiring DOM trong `app.js`/`index.html` (req 4.1, 4.3–4.6): nút "New lot" mở dialog, lỗi hiện cạnh field, nút gửi bị khoá khi đang chờ, đóng dialog và chọn lot mới khi `LOT_CREATED`, giữ dữ liệu khi lỗi, "Your lot" và nút bid bị disable. Repo không có harness DOM/trình duyệt (FE không có build step, chủ đích); mọi quyết định đã nằm trong hàm thuần có test (TC-4.x). Kiểm tra thủ công: chạy hệ thống, mở 2 tab, đăng lot ở tab A, thấy lot ở tab B, thử form sai và bid vào lot của chính mình.
