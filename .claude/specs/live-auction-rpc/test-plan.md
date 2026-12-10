# Test Plan

## Test environment
- **Stack:**
  - Java 25 (`release 25`), JDK 25 trên máy dev.
  - Maven 3.9 qua Maven Wrapper (`./mvnw`, tạo ở task 0).
  - JUnit Jupiter 6.1.3, AssertJ 3.27.7, Awaitility 4.x, Testcontainers 2.0.5 (`emqx/emqx:5.10.x`).
  - FE: Node 24 `node --test` (không cần npm install).
- **Quy ước:**
  - Unit test tên `*Test`, chạy bằng Surefire ở phase `test`.
  - Integration/e2e tên `*IT`, chạy bằng Failsafe ở phase `verify`.
  - Test cần Docker dùng `@Testcontainers(disabledWithoutDocker = true)`.
- **Focused test command:**
  - Unit: `./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false`
  - IT: `./mvnw -q -pl <module> -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=<Class>#<method>`
  - FE: `node --test 'frontend/test/**/*.test.mjs'`
- **Full suite command:** `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'`
- **Baseline (task 0, 2026-12-10):** `./mvnw verify` BUILD SUCCESS, 0 test (4 module rỗng); `node --test` 0 test, exit 0. Lưu ý: `node --test frontend/test/` sẽ fail khi thư mục chưa có file, nên dùng glob có dấu nháy.

## Test cases

### Req 1 – Cấu trúc project & cấu hình

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-1.1 | 1.1 | build | Given clone sạch, chỉ có JDK 25+, when `./mvnw verify`, then BUILD SUCCESS và mọi module có test chạy; trên JDK < 25, Enforcer báo lỗi rõ ràng | final verification (task 16) |
| TC-1.2 | 1.2 | build | Given `./mvnw -pl auction-server dependency:tree` và `-pl auction-gateway`, then cây phụ thuộc của mỗi module không chứa module kia | final verification (task 16) |
| TC-1.3 | 1.3 | build | Given build xong, then `target/generated-sources/sbe` có `PlaceBidRequestEncoder.java` và không file nào dưới `*/src/` thuộc package `protocol.sbe` | final verification (task 16) |
| TC-1.4 | 1.4 | build | Given `./mvnw package`, when `java -jar auction-server/target/auction-server.jar` và `auction-gateway.jar`, then mỗi process log dòng "started" và dừng sạch khi nhận Ctrl+C | final verification (task 16) |
| TC-1.5 | 1.5 | unit | Given env và props rỗng, when `ServerConfig.from`, then URI `localhost:2000`, stream 1001, anti-sniping 10000, 3 lot mặc định | `ServerConfigTest#usesDefaultsWhenNothingConfigured` |
| TC-1.6 | 1.5 | unit | Given env `AUCTION_ANTI_SNIPING_MS=5000` và prop `auction.anti.sniping.ms=7000`, then giá trị là 7000 | `ServerConfigTest#systemPropertyOverridesEnvironment` |
| TC-1.7 | 1.5 | unit | Given env `AUCTION_STREAM_ID=abc`, then `IllegalArgumentException` nêu tên key | `ServerConfigTest#rejectsNonNumericValueNamingTheKey` |
| TC-1.8 | 1.5 | unit | Given env/props rỗng, when `GatewayConfig.from`, then MQTT `tcp://localhost:1883`, timeout 2000, HTTP 8080, URI trả về `localhost:2001` | `GatewayConfigTest#usesDefaultsWhenNothingConfigured` |
| TC-1.9 | 1.5 | unit | Given env `AUCTION_REQUEST_TIMEOUT_MS=500`, then timeout 500 | `GatewayConfigTest#readsTimeoutFromEnvironment` |
| TC-1.10 | 1.5, 4.1 | unit | Given `"1\|Đồng hồ cổ\|1000000\|50000\|300;2\|Tranh\|500000\|10000\|60"`, when parse, then 2 `LotSpec` đúng field, tên Unicode giữ nguyên, duration tính bằng ms | `LotSpecParserTest#parsesMultipleLotsWithUnicodeNames` |
| TC-1.11 | 1.5 | unit | Given `"1\|Thiếu field\|100"`, then `IllegalArgumentException` chỉ ra entry hỏng | `LotSpecParserTest#rejectsEntryWithMissingFields` |
| TC-1.12 | 1.5 | unit | Given hai lot trùng `lotId`, then `IllegalArgumentException` | `LotSpecParserTest#rejectsDuplicateLotIds` |

### Req 2 – Giao thức SBE

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-2.1 | 2.1, 2.2 | unit | Given `ConnectRequest(stream=1001, uri="aeron:udp?endpoint=localhost:2001")`, when encode→decode, then bằng nhau | `CodecRoundTripTest#roundTripsConnectRequest` |
| TC-2.2 | 2.1, 2.2 | unit | Given `PlaceBidRequest` có bidderName `"Nguyễn Văn Ấn 🎯"`, when encode→decode, then mọi field bằng nhau | `CodecRoundTripTest#roundTripsPlaceBidWithVietnameseName` |
| TC-2.3 | 2.1, 2.2 | unit | Given `BidAccepted` và `BidRejected(reason=BID_TOO_LOW, minNextBid)`, when round-trip, then bằng nhau | `CodecRoundTripTest#roundTripsBidResponses` |
| TC-2.4 | 2.1, 2.2 | unit | Given `LotSnapshot` với 3 lot (một lot chưa có leader, chuỗi rỗng), when round-trip, then group 3 phần tử bằng nhau | `CodecRoundTripTest#roundTripsSnapshotWithLotGroup` |
| TC-2.5 | 2.1, 2.2 | unit | Given `SnapshotRequest`, `LotUpdated(extended=T)`, `LotClosed` không có người thắng, when round-trip, then bằng nhau | `CodecRoundTripTest#roundTripsEventsAndSnapshotRequest` |
| TC-2.6 | 2.3 | unit | Given amount `Long.MAX_VALUE` và `1`, when round-trip `PlaceBidRequest`, then giữ nguyên; kiểu field là `long` | `CodecRoundTripTest#preservesInt64AmountsAtBoundaries` |
| TC-2.7 | 2.4 | unit | Given một message `templateId=99` rồi một `SnapshotRequest` hợp lệ, when server handler xử lý cả hai, then chỉ có 1 `LotSnapshot` được gửi, không exception | `ServerMessageHandlerTest#ignoresUnknownTemplateAndHandlesNextMessage` |
| TC-2.8 | 2.4 | unit | Given header có `schemaId=42`, when server handler xử lý, then không gửi gì và state không đổi | `ServerMessageHandlerTest#ignoresMessageFromForeignSchema` |
| TC-2.9 | 2.4 | unit | Given message `templateId` lạ gửi tới gateway adapter, then listener không được gọi; message hợp lệ sau đó vẫn được giao | `GatewayAdapterTest#ignoresUnknownTemplateAndDeliversNextMessage` |

### Req 3 – Kết nối RPC Aeron

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-3.1 | 3.1 | integration | Given server chưa chạy, when gateway start, then gateway không READY; when server start, then gateway READY trong 5 giây | `AeronRpcIT#gatewayBecomesReadyOnlyAfterServerConnectsBack` |
| TC-3.2 | 3.2 | unit | Given `ConnectRequest(stream, uri)`, when handler xử lý, then `ConnectionListener` nhận đúng uri và stream | `ServerMessageHandlerTest#connectRequestOpensReturnChannelWithGivenUriAndStream` |
| TC-3.3 | 3.3 | integration | Given hệ thống READY, when gateway gửi 200 bid tăng dần liên tiếp, then nhận đủ 200 `BidAccepted` và server vẫn chạy | `AeronRpcIT#serverKeepsServingAfterFirstResponse` |
| TC-3.4 | 3.4 | unit | Given `PlaceBidRequest(correlationId=777)`, when handler xử lý, then `BidAccepted.correlationId==777` | `ServerMessageHandlerTest#responseCarriesRequestCorrelation` |
| TC-3.5 | 3.4 | integration | Given hai request xen kẽ (bid + snapshot) qua Aeron thật, then mỗi reply MQTT mang đúng `requestId` của request tương ứng | `AeronRpcIT#repliesAreMatchedToRequestsByCorrelation` |
| TC-3.6 | 3.5 | unit | Given `offer` trả `BACK_PRESSURED` 2 lần rồi vị trí dương, when `send` (maxRetries 3), then true và `offer` được gọi 3 lần | `AeronSenderTest#retriesOnBackPressureThenSucceeds` |
| TC-3.7 | 3.5 | unit | Given `offer` luôn trả `ADMIN_ACTION`, when `send` (maxRetries 3), then false sau đúng 3 lần thử | `AeronSenderTest#givesUpAfterMaxRetries` |
| TC-3.8 | 3.5 | unit | Given `offer` trả `NOT_CONNECTED`, when `send`, then false ngay sau 1 lần thử | `AeronSenderTest#failsFastWhenNotConnected` |
| TC-3.9 | 3.5 | unit | Given sink trả false, when FE gửi bid hợp lệ, then reply `ERROR SERVER_UNAVAILABLE` kèm requestId và không còn pending | `GatewayBridgeTest#repliesServerUnavailableWhenSendFails` |
| TC-3.10 | 3.6 | integration | Given `ServerRuntime` và `GatewayRuntime` đang chạy, when `close()`, then không còn agent thread và thư mục Aeron đã bị xoá | `AeronRpcIT#runtimesReleaseThreadsAndAeronDirectoriesOnClose` |
| TC-3.11 | 3.7 | unit | Given gateway chưa READY, when FE gửi bid, then `ERROR SERVER_UNAVAILABLE` và không gửi gì | `GatewayBridgeTest#repliesServerUnavailableWhenNotReady` |
| TC-3.12 | 3.7 | unit | Given 2 request đang pending, when `onServerDisconnected`, then cả 2 nhận `ERROR SERVER_UNAVAILABLE`, bảng pending rỗng | `GatewayBridgeTest#failsAllPendingRequestsOnServerDisconnect` |
| TC-3.13 | 3.7 | integration | Given hệ thống READY, when server runtime close rồi start lại, then gateway trả `SERVER_UNAVAILABLE` lúc server tắt và READY lại, bid sau đó được chấp nhận | `AeronRpcIT#gatewayReconnectsAfterServerRestart` |

### Req 4 – Engine đấu giá

Mặc định trong các test: lot 1 có giá khởi điểm 1_000_000, bước giá 50_000, thời lượng 300_000 ms, start ở t=0, anti-sniping 10_000 ms.

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-4.1 | 4.1 | unit | Given 2 LotSpec, when tạo book ở t=0, then snapshot có 2 lot OPEN, current=starting, bidCount 0, leader rỗng, endsAt=duration | `AuctionBookTest#startsAllLotsOpenAtStartingPriceWithoutLeader` |
| TC-4.2 | 4.2 | unit | Given lot chưa có bid, when bid đúng 1_000_000, then Accepted, current=1_000_000, leader=bidder | `AuctionBookTest#acceptsFirstBidEqualToStartingPrice` |
| TC-4.3 | 4.2 | unit | Given current 1_000_000 của A, when B bid 1_050_000, then Accepted, bidCount 2, leader B | `AuctionBookTest#acceptsBidEqualToCurrentPlusIncrement` |
| TC-4.4 | 4.3 | unit | Given lot chưa có bid, when bid 999_999, then Rejected BID_TOO_LOW, minNextBid 1_000_000, state không đổi | `AuctionBookTest#rejectsFirstBidBelowStartingPrice` |
| TC-4.5 | 4.3 | unit | Given current 1_000_000, when B bid 1_049_999, then Rejected BID_TOO_LOW, minNextBid 1_050_000 | `AuctionBookTest#rejectsBidOneBelowMinimumIncrement` |
| TC-4.6 | 4.4 | unit | Given lotId 999 không tồn tại, then Rejected UNKNOWN_LOT | `AuctionBookTest#rejectsUnknownLot` |
| TC-4.7 | 4.5 | unit | Given lot đã đóng qua `closeExpired`, when bid, then Rejected LOT_CLOSED | `AuctionBookTest#rejectsBidOnClosedLot` |
| TC-4.8 | 4.5 | unit | Given lot OPEN, chưa gọi `closeExpired`, when bid tại nowMs == endsAt, then Rejected LOT_CLOSED | `AuctionBookTest#rejectsBidAtEndTimeEvenBeforeTimerCloses` |
| TC-4.9 | 4.6 | unit | Given A đang dẫn đầu, when A bid cao hơn, then Rejected ALREADY_LEADING, state không đổi | `AuctionBookTest#rejectsBidFromCurrentLeader` |
| TC-4.10 | 4.7 | unit | Given amount 0 hoặc -1, then Rejected INVALID_AMOUNT (parameterized) | `AuctionBookTest#rejectsNonPositiveAmount` |
| TC-4.11 | 4.7, 4.4 | unit | Given amount 0 cho lotId không tồn tại, then lý do là INVALID_AMOUNT (thứ tự kiểm tra) | `AuctionBookTest#invalidAmountTakesPrecedenceOverUnknownLot` |
| TC-4.12 | 4.8 | unit | Given A rồi B cùng bid 1_000_000, then A Accepted, B Rejected BID_TOO_LOW với minNextBid 1_050_000 | `AuctionBookTest#firstOfTwoEqualBidsWins` |
| TC-4.13 | 4.9 | unit | Given endsAt 300_000, when bid được chấp nhận ở t=295_000, then endsAt=305_000 và extended=true | `AuctionBookTest#extendsEndWhenBidLandsInsideAntiSnipingWindow` |
| TC-4.14 | 4.9 | unit | Given endsAt 300_000, when bid ở t=290_000 (còn đúng 10_000), then endsAt=300_000 (= now + window), extended=true | `AuctionBookTest#extendsAtExactWindowBoundary` |
| TC-4.15 | 4.9 | unit | Given bid ở t=289_999 (còn 10_001), then endsAt giữ 300_000, extended=false | `AuctionBookTest#doesNotExtendOutsideWindow` |
| TC-4.16 | 4.9 | unit | Given bid bị từ chối ở t=295_000, then endsAt không đổi | `AuctionBookTest#rejectedBidNeverExtends` |
| TC-4.17 | 4.10 | unit | Given A dẫn đầu ở 1_050_000, when `closeExpired(300_000)`, then trả 1 lot CLOSED, winner A, amount 1_050_000 | `AuctionBookTest#closesExpiredLotWithWinner` |
| TC-4.18 | 4.10 | unit | Given lot không có bid, when `closeExpired(endsAt)`, then CLOSED với leader rỗng | `AuctionBookTest#closesLotWithoutBidsWithNoWinner` |
| TC-4.19 | 4.10 | unit | Given `closeExpired(endsAt - 1)`, then danh sách rỗng, lot vẫn OPEN | `AuctionBookTest#doesNotCloseBeforeEndTime` |
| TC-4.20 | 4.10 | unit | Given lot đã đóng, when `closeExpired` gọi lại ở thời điểm muộn hơn, then danh sách rỗng | `AuctionBookTest#closesEachLotOnlyOnce` |
| TC-4.21 | 4.11 | unit | Given 2 lot (1 có leader, 1 đã đóng), when `snapshot()`, then đủ field cho cả 2, đúng status | `AuctionBookTest#snapshotReflectsCurrentStateOfEveryLot` |
| TC-4.22 | 4.2, 3.4 | unit | Given bid hợp lệ dạng SBE, when handler xử lý, then gửi đúng 2 message theo thứ tự `BidAccepted`, `LotUpdated` (leader, price, minNextBid, endsAt) | `ServerMessageHandlerTest#acceptedBidSendsBidAcceptedThenLotUpdated` |
| TC-4.23 | 4.3 | unit | Given bid quá thấp dạng SBE, then chỉ gửi 1 `BidRejected(BID_TOO_LOW, minNextBid)` | `ServerMessageHandlerTest#rejectedBidSendsOnlyBidRejected` |
| TC-4.24 | 4.10 | unit | Given clock (`CachedEpochClock`) qua endsAt, when `onTimer`, then gửi `LotClosed` 1 lần; `onTimer` lần 2 không gửi gì | `ServerMessageHandlerTest#timerSendsLotClosedOnceWhenLotExpires` |
| TC-4.25 | 4.11 | unit | Given `SnapshotRequest(corr=5)`, then gửi `LotSnapshot(corr=5, serverTimeMs=clock)` chứa mọi lot | `ServerMessageHandlerTest#snapshotRequestRepliesWithAllLots` |
| TC-4.26 | 4.12 | unit | Given `CachedEpochClock` đặt ở 295_000, when bid qua handler, then `LotUpdated.endsAtMs=305_000` (handler lấy giờ từ clock được inject) | `ServerMessageHandlerTest#usesInjectedClockForBidTime` |
| TC-4.27 | 3.2 | unit | Given chưa có `ConnectRequest` (không có sink), when bid đến, then book vẫn xử lý, không exception, không gửi gì | `ServerMessageHandlerTest#dropsResponsesWhenNoReturnChannel` |

### Req 5 – Gateway

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-5.1 | 5.1 | integration | Given EMQX (Testcontainers) và `PahoMqttPort` đã kết nối, when client khác publish lên `auction/cmd/bid-A`, then handler nhận `("bid-A", payload)` | `PahoMqttPortIT#deliversCommandWithBidderIdFromTopic` |
| TC-5.2 | 5.1 | integration | Given `PahoMqttPort`, when `publish("auction/events", json)`, then client khác subscribe nhận đúng payload | `PahoMqttPortIT#publishesToTopic` |
| TC-5.3 | 5.2 | unit | Given JSON PLACE_BID hợp lệ, when parse, then `PlaceBid` đúng field, bidderId lấy từ topic, tên đã trim | `FeCommandParserTest#parsesPlaceBid` |
| TC-5.4 | 5.5 | unit | Given `{"type":"GET_SNAPSHOT","requestId":"r2"}`, then `GetSnapshot` | `FeCommandParserTest#parsesGetSnapshot` |
| TC-5.5 | 5.2 | unit | Given PLACE_BID hợp lệ, when bridge nhận, then sink nhận 1 `PlaceBidRequest` SBE với correlation mới (khác nhau giữa 2 lệnh), lotId, amount, bidderId, name đúng | `GatewayBridgeTest#encodesPlaceBidAsSbeWithFreshCorrelation` |
| TC-5.6 | 5.3 | unit | Given pending corr=1 của bid-A/r1, when `onBidAccepted(1,...)`, then publish `auction/reply/bid-A` với `{"type":"BID_ACCEPTED","requestId":"r1",...}` | `GatewayBridgeTest#publishesBidAcceptedToBidderReplyTopic` |
| TC-5.7 | 5.3 | unit | Given pending, when `onBidRejected(BID_TOO_LOW, 1_050_000)`, then reply `BID_REJECTED` có `reason` và `minNextBid` | `GatewayBridgeTest#publishesBidRejectedWithReasonAndMinNextBid` |
| TC-5.8 | 5.4 | unit | Given `onLotUpdated`, then publish `auction/events` `LOT_UPDATED` đủ field, không có gì trên reply topic | `GatewayBridgeTest#publishesLotUpdatedToEventsTopic` |
| TC-5.9 | 5.4 | unit | Given `onLotClosed` có winner, then publish `auction/events` `LOT_CLOSED` có winnerId/winnerName/amount | `GatewayBridgeTest#publishesLotClosedToEventsTopic` |
| TC-5.10 | 5.4 | unit | Given `LotClosed` với winner rỗng, when tạo JSON, then không có field winnerId/winnerName/amount | `ReplyJsonTest#lotClosedWithoutWinnerOmitsWinnerFields` |
| TC-5.11 | 5.5 | unit | Given GET_SNAPSHOT từ bid-A, when bridge nhận rồi `onSnapshot(corr, lots, serverTime)`, then sink nhận `SnapshotRequest` và reply `SNAPSHOT` lên `auction/reply/bid-A` với `lots` và `serverTime` | `GatewayBridgeTest#snapshotRequestRoundTripsToBidderReplyTopic` |
| TC-5.12 | 5.6 | unit | Given payload `{not json`, then `ValidationException` | `FeCommandParserTest#rejectsMalformedJson` |
| TC-5.13 | 5.6 | unit | Given thiếu `lotId` (parameterized: lotId, amount, requestId, bidderName, type), then `ValidationException` nêu tên field | `FeCommandParserTest#rejectsMissingRequiredField` |
| TC-5.14 | 5.6 | unit | Given amount `1.5`, `"100"`, `1e30` (parameterized), then `ValidationException` | `FeCommandParserTest#rejectsNonIntegerAmount` |
| TC-5.15 | 5.6 | unit | Given bidderName `"   "`, then `ValidationException` | `FeCommandParserTest#rejectsBlankBidderName` |
| TC-5.16 | 5.6 | unit | Given bidderName 33 code point, then reject; 32 code point tiếng Việt (`"Ấ".repeat(32)`) thì chấp nhận | `FeCommandParserTest#enforcesBidderNameLengthOf32CodePoints` |
| TC-5.17 | 5.6 | unit | Given `type":"DELETE_ALL"`, then `ValidationException` | `FeCommandParserTest#rejectsUnknownType` |
| TC-5.18 | 5.6 | unit | Given bidderId từ topic là `"a/b"` hoặc `""` hoặc 65 ký tự, then `ValidationException` | `FeCommandParserTest#rejectsInvalidBidderId` |
| TC-5.19 | 5.6 | unit | Given payload hỏng có `requestId:"r9"`, when bridge nhận, then reply `ERROR INVALID_REQUEST` kèm `requestId:"r9"`, sink không nhận gì | `GatewayBridgeTest#invalidCommandRepliesInvalidRequestWithoutContactingServer` |
| TC-5.27 | 5.6 | unit | Given bidderId trong topic không hợp lệ (65 ký tự), when bridge nhận lệnh, then không gửi tới server và không publish reply (không có topic reply hợp lệ để trả lời) | `GatewayBridgeTest#dropsCommandWithInvalidBidderIdWithoutReplying` |
| TC-5.20 | 5.7 | unit | Given register ở t=0 với timeout 2000, when `expire(1999)`, then rỗng; `expire(2000)`, then trả request đó | `PendingRequestsTest#expiresExactlyAtDeadline` |
| TC-5.21 | 5.7 | unit | Given register 2 request, when `complete(corr1)`, then trả request 1; `complete(corr1)` lần 2 trả rỗng | `PendingRequestsTest#completeRemovesRequest` |
| TC-5.22 | 5.7 | unit | Given bid gửi ở t=0, when clock 2000 và `onTimer`, then reply `ERROR TIMEOUT` kèm requestId | `GatewayBridgeTest#repliesTimeoutWhenServerDoesNotAnswer` |
| TC-5.23 | 5.8 | unit | Given request đã timeout, when `onBidAccepted` cho correlation đó đến muộn, then không có publish nào thêm lên reply topic | `GatewayBridgeTest#ignoresLateResponseAfterTimeout` |
| TC-5.24 | 5.8 | unit | Given correlation 12345 chưa từng đăng ký, when `onBidRejected`, then không publish | `GatewayBridgeTest#ignoresResponseWithUnknownCorrelation` |
| TC-5.25 | 5.9 | integration | Given `PahoMqttPort` đã subscribe, when broker kick client qua REST API, then trong 10 giây port kết nối lại và message mới publish lên `auction/cmd/bid-B` vẫn được giao | `PahoMqttPortIT#resubscribesAfterConnectionLoss` |
| TC-5.26 | 2.1, 5.3 | unit | Given buffer SBE `BidAccepted`, `BidRejected`, `LotSnapshot`, `LotUpdated`, `LotClosed`, when `GatewayAdapter.onFragment`, then listener nhận đúng callback và field | `GatewayAdapterTest#decodesEveryServerMessageToListener` |

### Req 6 – FE (logic thuần, `node --test`)

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-6.1 | 6.1 | unit (JS) | Given state rỗng, when `applySnapshot` với 3 lot, then state có 3 lot theo lotId và `clockOffset = serverTime - now` | `frontend/test/auction-state.test.mjs#applySnapshot replaces lots and computes clock offset` |
| TC-6.2 | 6.2 | unit (JS) | Given lot chưa có bid → `suggestedBid` = startingPrice (= minNextBid); lot có bid → current + increment | `auction-state.test.mjs#suggestedBid uses minNextBid` |
| TC-6.3 | 6.2 | unit (JS) | Given endsAt, now, offset, when `remainingMs`, then đúng hiệu; khi quá giờ thì 0 (không âm) | `auction-state.test.mjs#remainingMs applies offset and clamps at zero` |
| TC-6.4 | 6.3 | unit (JS) | Given state có lot 1, when `applyEvent(LOT_UPDATED)`, then lot 1 cập nhật, các lot khác giữ nguyên, feed có 1 dòng mới ở đầu | `auction-state.test.mjs#applyEvent LOT_UPDATED updates lot and prepends feed` |
| TC-6.5 | 6.3 | unit (JS) | Given feed 50 dòng, when thêm event, then feed vẫn 50 dòng, dòng cũ nhất bị bỏ | `auction-state.test.mjs#feed is capped at 50 entries` |
| TC-6.6 | 6.4 | unit (JS) | Given mỗi code `BID_TOO_LOW` (kèm minNextBid định dạng VND), `UNKNOWN_LOT`, `LOT_CLOSED`, `ALREADY_LEADING`, `INVALID_AMOUNT`, `INVALID_REQUEST`, `TIMEOUT`, `SERVER_UNAVAILABLE`, `SERVER_BUSY`, then thông điệp tiếng Việt riêng; code lạ → thông điệp chung | `auction-state.test.mjs#errorMessageVi maps every code` |
| TC-6.7 | 6.5 | unit (JS) | Given `applyEvent(LOT_CLOSED)` có winner, then lot CLOSED, winner được gán, `canBid(lot)` false; không có winner → nhãn "Không có người thắng" | `auction-state.test.mjs#applyEvent LOT_CLOSED closes lot and disables bidding` |
| TC-6.8 | 6.6 | unit (JS) | Given storage rỗng, when `loadOrCreateIdentity`, then gọi prompt, lưu tên + bidderId hợp lệ (`^[A-Za-z0-9_-]{1,64}$`) | `auction-state.test.mjs#creates and stores identity on first visit` |
| TC-6.9 | 6.6 | unit (JS) | Given storage đã có identity, then không gọi prompt, trả identity cũ | `auction-state.test.mjs#reuses stored identity` |
| TC-6.10 | 6.6 | unit (JS) | Given prompt trả `"  "` rồi `"An"`, then hỏi lại và lưu `"An"` | `auction-state.test.mjs#re-prompts on blank name` |
| TC-6.11 | 6.3 | unit (JS) | Given `applyEvent` cho lotId chưa có trong state, then state không đổi (chờ snapshot) | `auction-state.test.mjs#ignores events for unknown lots` |

### Req 7 – Chạy local & e2e

| ID | Req | Level | Given / When / Then | Test (file#method) |
|---|---|---|---|---|
| TC-7.1 | 7.2 | e2e | Given EMQX (Testcontainers), server + gateway runtime, 2 client MQTT A và B đóng vai FE, when A gửi PLACE_BID hợp lệ, then B nhận `LOT_UPDATED` trong ≤ 1 giây và A nhận `BID_ACCEPTED` | `AuctionE2EIT#acceptedBidFromOneTabReachesOtherTabWithinOneSecond` |
| TC-7.2 | 6.4, 5.3 | e2e | Given cùng setup, when A gửi bid quá thấp, then A nhận `BID_REJECTED`; B không nhận gì trên reply/events trong 500 ms | `AuctionE2EIT#rejectedBidIsVisibleOnlyToSender` |
| TC-7.3 | 6.1, 5.5 | e2e | Given cùng setup, when client mới gửi GET_SNAPSHOT, then nhận `SNAPSHOT` với đủ lot cấu hình | `AuctionE2EIT#newClientReceivesSnapshot` |
| TC-7.4 | 7.3 | integration | Given `StaticFileServer` ở port ngẫu nhiên, when GET `/`, then 200, `text/html`, body chứa `<title>` của trang | `StaticFileServerTest#servesIndexAtRoot` |
| TC-7.5 | 7.3 | integration | Given GET `/js/app.js`, then 200 và `Content-Type: text/javascript` | `StaticFileServerTest#servesJavaScriptWithCorrectContentType` |
| TC-7.6 | 7.3 | integration | Given GET `/../pom.xml` (đã encode) hoặc `/missing.js`, then 404 | `StaticFileServerTest#returns404ForTraversalAndMissingFiles` |
| TC-7.7 | 7.3, 6.8 | integration | Given jar gateway đã build, then classpath có `web/index.html`, `web/js/app.js` và không có `web/test/` | `StaticFileServerTest#frontendIsPackagedWithoutTests` |

## Property tests

Không dùng thêm thư viện property-based. Dùng `@ParameterizedTest` với 50 seed `java.util.Random` cố định để sinh chuỗi lệnh, nên test chạy lại luôn ra cùng kết quả.

| ID | Property | Validates | Approach |
|---|---|---|---|
| TC-P1 | P-1 | 4.2, 4.3, 4.8 | `AuctionBookPropertyTest#acceptedPricesStrictlyIncreaseAndRespectMinimum`: 200 bid ngẫu nhiên (5 bidder, amount quanh minNextBid ± 2 increment, thời gian tăng dần); với mỗi Accepted, assert amount ≥ minNextBid trước đó và > giá trước |
| TC-P2 | P-2 | 4.3–4.7 | `AuctionBookPropertyTest#rejectedBidsNeverChangeState`: cùng generator, thêm lotId lạ và amount ≤ 0; với mỗi Rejected, snapshot trước bằng snapshot sau |
| TC-P3 | P-3 | 4.5, 4.10 | `AuctionBookPropertyTest#everyLotClosesExactlyOnce`: xen kẽ bid và `closeExpired` theo thời gian tăng tới quá mọi endsAt; mỗi lotId xuất hiện đúng 1 lần trong tổng các kết quả `closeExpired`, và bid sau khi đóng luôn bị `LOT_CLOSED` |
| TC-P4 | P-4 | 2.2 | `CodecRoundTripTest#roundTripsRandomPlaceBids`: 50 seed, chuỗi Unicode ngẫu nhiên (gồm ký tự tiếng Việt, emoji) và long ngẫu nhiên |
| TC-P5 | P-5 | 3.4, 3.7, 5.3, 5.7, 5.8 | `GatewayBridgePropertyTest#everyValidRequestGetsExactlyOneReply`: 50 seed; xen kẽ ngẫu nhiên giữa lệnh FE, response (đúng hạn/muộn/trùng), tick clock, disconnect; đếm số reply theo requestId, tất cả đều phải == 1 |
| TC-P6 | P-6 | 4.9 | `AuctionBookPropertyTest#endTimeNeverDecreases`: theo dõi endsAt sau mỗi thao tác trong chuỗi ngẫu nhiên |

## Coverage matrix

| Criterion | Test cases |
|---|---|
| 1.1 | TC-1.1 |
| 1.2 | TC-1.2 |
| 1.3 | TC-1.3 |
| 1.4 | TC-1.4 |
| 1.5 | TC-1.5 – TC-1.12 |
| 2.1 | TC-2.1 – TC-2.5, TC-5.26 |
| 2.2 | TC-2.1 – TC-2.5, TC-P4 |
| 2.3 | TC-2.6 |
| 2.4 | TC-2.7, TC-2.8, TC-2.9 |
| 3.1 | TC-3.1 |
| 3.2 | TC-3.2, TC-4.27 |
| 3.3 | TC-3.3 |
| 3.4 | TC-3.4, TC-3.5, TC-4.22, TC-P5 |
| 3.5 | TC-3.6, TC-3.7, TC-3.8, TC-3.9 |
| 3.6 | TC-3.10, TC-1.4 |
| 3.7 | TC-3.11, TC-3.12, TC-3.13, TC-P5 |
| 4.1 | TC-4.1, TC-1.10 |
| 4.2 | TC-4.2, TC-4.3, TC-4.22, TC-P1 |
| 4.3 | TC-4.4, TC-4.5, TC-4.23, TC-P1, TC-P2 |
| 4.4 | TC-4.6, TC-4.11, TC-P2 |
| 4.5 | TC-4.7, TC-4.8, TC-P2, TC-P3 |
| 4.6 | TC-4.9, TC-P2 |
| 4.7 | TC-4.10, TC-4.11, TC-P2 |
| 4.8 | TC-4.12, TC-P1 |
| 4.9 | TC-4.13 – TC-4.16, TC-P6 |
| 4.10 | TC-4.17 – TC-4.20, TC-4.24, TC-P3 |
| 4.11 | TC-4.21, TC-4.25 |
| 4.12 | TC-4.26 (clock được inject); single-thread xem "Not automated" |
| 5.1 | TC-5.1, TC-5.2 |
| 5.2 | TC-5.3, TC-5.5 |
| 5.3 | TC-5.6, TC-5.7, TC-5.26, TC-7.2, TC-P5 |
| 5.4 | TC-5.8, TC-5.9, TC-5.10 |
| 5.5 | TC-5.4, TC-5.11, TC-7.3 |
| 5.6 | TC-5.12 – TC-5.19, TC-5.27 |
| 5.7 | TC-5.20, TC-5.21, TC-5.22, TC-P5 |
| 5.8 | TC-5.23, TC-5.24, TC-P5 |
| 5.9 | TC-5.25 |
| 6.1 | TC-6.1, TC-7.3 (+ thủ công) |
| 6.2 | TC-6.2, TC-6.3 (+ thủ công phần hiển thị) |
| 6.3 | TC-6.4, TC-6.5, TC-6.11, TC-7.1 |
| 6.4 | TC-6.6, TC-7.2 |
| 6.5 | TC-6.7 |
| 6.6 | TC-6.8, TC-6.9, TC-6.10 |
| 6.7 | thủ công (xem dưới) |
| 6.8 | TC-7.7 (+ thủ công) |
| 7.1 | thủ công (xem dưới) |
| 7.2 | TC-7.1 |
| 7.3 | TC-7.4 – TC-7.7 |

## Not automated
- **4.12 (một agent thread duy nhất):** đây là ràng buộc kiến trúc, không có assertion nào hợp lý để kiểm. Thay vào đó, code review ở task cuối xác nhận `AuctionBook` chỉ được gọi từ `ServerAgent.doWork`.
- **6.1 (phần kết nối/subscribe), 6.2 (render), 6.7 (badge "Mất kết nối" và lấy lại snapshot), 6.8 (không có bước build): phần DOM/MQTT.js trong `app.js`.** Kiểm thủ công theo checklist ở task 16:
  1. Mở 2 tab với 2 tên khác nhau.
  2. Bid ở tab A thì tab B cập nhật trong vòng 1 giây.
  3. Bid thấp ở A thì chỉ A hiện lỗi tiếng Việt.
  4. Bid ở 10 giây cuối thì đồng hồ được gia hạn.
  5. Hết giờ thì hiện người thắng và khoá nút.
  6. `docker compose stop emqx` thì hiện badge "Mất kết nối"; `start` lại thì tự kết nối và nạp lại snapshot.

  Lý do: tự động hoá bằng browser (Playwright) sẽ kéo thêm npm và browser vào build. Không đáng với một FE demo, vì logic đã tách ra `auction-state.js` và được test bằng `node --test`.
- **7.1 (`docker compose up`):** kiểm thủ công ở task 16 bằng `docker compose up -d && nc -z localhost 1883 && nc -z localhost 8083`. Test tự động dùng cùng image tag qua Testcontainers, nên cấu hình broker vẫn được phủ.
- **TC-1.1 – TC-1.4:** chạy bằng lệnh build ở task 16 (final verification), không phải test JUnit.
