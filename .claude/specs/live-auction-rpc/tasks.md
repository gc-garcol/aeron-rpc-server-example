# Implementation Plan

Focused test:
- Unit: `./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false`
- IT: `./mvnw -q -pl <module> -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=<Class>`
- FE: `node --test 'frontend/test/**/*.test.mjs'`

Full suite: `./mvnw verify && node --test 'frontend/test/**/*.test.mjs'`

Definition of done for every task:
1. Its test cases were written first and seen failing for the expected reason (RED).
2. The minimal code makes them pass (GREEN), then the code is cleaned up with tests still green (REFACTOR).
3. The full suite passes. No test is skipped, disabled or weakened.

- [x] 0. Establish the test baseline
  - Parent `pom.xml`:
    - `dependencyManagement`: Aeron 1.54.4, SBE 1.42.1, Paho 1.2.5, Jackson, slf4j/logback, JUnit BOM 6.1.3, AssertJ 3.27.7, Awaitility, Testcontainers 2.0.5.
    - `pluginManagement`: compiler `release 25`; Enforcer `requireJavaVersion [25,)`; Surefire/Failsafe 3.6.1 with argLine `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED`; exec, build-helper, shade.
  - Maven Wrapper (`mvn wrapper:wrapper`).
  - `.mvn/jvm.config` with the Unsafe/native-access flags so `exec:java` (SbeTool) does not print JDK 25 warnings.
  - Modules `auction-protocol`, `auction-server`, `auction-gateway`, `auction-e2e` with an empty pom; `frontend/` with an empty `test/`.
  - `.gitignore` also ignores `target/`.
  - Run `./mvnw verify` and `node --test 'frontend/test/**/*.test.mjs'`, then record the baseline in test-plan.md (expected: BUILD SUCCESS, 0 tests).
  - Done: baseline recorded: mvn verify BUILD SUCCESS 0 tests; node --test 0 tests. Mockito dropped: AeronSender takes an `Offerer` function (`Publication::offer`) so no mock is needed.

- [x] 1. SBE schema and codecs generated at build time
  - Tests: TC-2.1, TC-2.2, TC-2.3, TC-2.4, TC-2.5, TC-2.6, TC-P4
  - RED: write `auction-protocol/src/test/java/com/example/auction/protocol/CodecRoundTripTest.java`. Expected failure: compile error, the `com.example.auction.protocol.sbe` classes do not exist yet. Then add a schema containing only `messageHeader` + `ConnectRequest` to get an assertion-level RED for the remaining messages. Honest note: codecs are generated, so the main RED is "class does not exist"; for that step, the build failing at the right spot counts as RED.
  - GREEN:
    - `auction-protocol/src/main/resources/sbe/auction-schema.xml` (8 messages, 3 enums).
    - `exec-maven-plugin` runs `SbeTool` at `generate-sources`, and `build-helper` adds the source directory.
  - REFACTOR: shared encode/decode helpers in the test (buffer + header).
  - _Requirements: 2.1, 2.2, 2.3, 1.3_
  - Done: TC-2.1–2.6, TC-P4 failed to compile (package protocol.sbe does not exist) → schema + SbeTool codegen → 56 pass; full suite BUILD SUCCESS

- [x] 2. `AeronSender` sends with bounded retries
  - Tests: TC-3.6, TC-3.7, TC-3.8
  - RED: `auction-protocol/src/test/java/.../AeronSenderTest.java` with a lambda `Offerer` returning scripted results. Expected failure: `send` (empty skeleton returning `false`) → TC-3.6 asserts true and fails.
  - GREEN: `MessageSink`, `AeronSender` in `com.example.auction.protocol`.
  - REFACTOR: none expected.
  - _Requirements: 3.5_
  - Done: TC-3.6, 3.7, 3.8 failed (skeleton returned false / 0 offer calls) → pass; full suite BUILD SUCCESS (59 tests)

- [x] 3. Lot configuration and core bid rules
- [x] 3.1 Parse lots from configuration
  - Tests: TC-1.10, TC-1.11, TC-1.12
  - RED: `auction-server/src/test/java/com/example/auction/server/domain/LotSpecParserTest.java`. Expected failure: `parse` returns an empty list or throws `UnsupportedOperationException`.
  - GREEN: `LotSpec`, `LotSpecParser`.
  - _Requirements: 1.5, 4.1_
- [x] 3.2 Accept and reject bids
  - Tests: TC-4.1, TC-4.2, TC-4.3, TC-4.4, TC-4.5, TC-4.6, TC-4.7, TC-4.8, TC-4.9, TC-4.10, TC-4.11, TC-4.12, TC-4.21
  - RED: `auction-server/src/test/java/.../domain/AuctionBookTest.java`. Expected failure: `placeBid` skeleton returns `Rejected(UNKNOWN_LOT)` for every bid, and `snapshot()` returns an empty list.
    - TC-4.7 needs `closeExpired`: in this task, write the minimal version (close when `now ≥ endsAt`, no winner yet).
  - GREEN: `AuctionBook`, `Lot`, `LotView`, `LotStatus`, `BidOutcome`, `RejectReason` in `auction-server/.../domain/`, checking in the order described in the design.
  - REFACTOR: move rule checks into small private methods; keep `Lot` mutable but `LotView` immutable.
  - _Requirements: 4.1–4.8, 4.11_
  - Done: TC-1.10–1.12 failed (parse returned empty) → pass; TC-4.1–4.12, 4.21: 14/15 failed (skeleton); TC-4.6 passed against the skeleton because it returned UNKNOWN_LOT for everything, still valid → all pass; full suite 77 tests green

- [x] 4. Anti-sniping, lot closing and auction-rule properties
  - Tests: TC-4.13, TC-4.14, TC-4.15, TC-4.16, TC-4.17, TC-4.18, TC-4.19, TC-4.20, TC-P1, TC-P2, TC-P3, TC-P6
  - RED: add tests to `AuctionBookTest` and create `AuctionBookPropertyTest`. Expected failure:
    - `endsAtMs` is never extended (TC-4.13/14 fail).
    - `closeExpired` does not record the winner, or returns a lot again on a second call (TC-4.17/20).
    - TC-P1/P2 may already pass after task 3. If so, record that in this file as "behavior already exists" and check the generator by temporarily breaking the rule (record the result).
  - GREEN: anti-sniping logic in `placeBid`; `closeExpired` returns each lot only once, with the winner.
  - REFACTOR: none expected.
  - _Requirements: 4.2, 4.3, 4.5, 4.8, 4.9, 4.10_
  - Done: TC-4.13, 4.14 failed (endsAt not extended) → pass. TC-4.15–4.20, TC-P1–P3 passed immediately (closeExpired was already complete in task 3: behavior already exists); mutants killed: low-bid → P1, repeated close → P3, leader bid mutating state → P2, extension shortening end → P6. Full suite 285 tests green

- [x] 5. Server handler: SBE ↔ `AuctionBook`
  - Tests: TC-2.7, TC-2.8, TC-3.2, TC-3.4, TC-4.22, TC-4.23, TC-4.24, TC-4.25, TC-4.26, TC-4.27
  - RED: `auction-server/src/test/java/.../transport/ServerMessageHandlerTest.java` using `CapturingSink` (test fixture) and `CachedEpochClock`. Expected failure: the `onMessage` skeleton does nothing, so the sink receives 0 messages.
  - GREEN: `ServerMessageHandler`, `ConnectionListener`, `ServerAdapter` (`FragmentHandler` delegating to the handler).
  - REFACTOR: dispatch with `switch` on `templateId`; reuse encoders/buffer (no per-message allocation).
  - _Requirements: 2.4, 3.2, 3.4, 4.2, 4.3, 4.10, 4.11, 4.12_
  - Done: TC-2.7, 2.8, 3.2, 3.4, 4.22–4.27: 9/10 failed (skeleton sent nothing); TC-2.8 (foreign schema) passed against the skeleton because it only asserts nothing happens → all pass; full suite 295 tests green

- [x] 6. Server configuration, agent and runtime
  - Tests: TC-1.5, TC-1.6, TC-1.7
  - RED: `auction-server/src/test/java/.../ServerConfigTest.java`. Expected failure: the `ServerConfig.from` skeleton returns null/0.
  - GREEN:
    - `ServerConfig`.
    - `ServerAgent`: non-blocking duty cycle; opens the return publication when a `ConnectRequest` arrives and attaches the sink once it is connected; calls `handler.onTimer()`.
    - `ServerRuntime` (embedded MediaDriver + Aeron + AgentRunner, `AutoCloseable`).
    - `ServerMain` (`ShutdownSignalBarrier`).
    - Shade plugin builds `auction-server.jar` with `Main-Class` and `Add-Opens`.
  - Note: `ServerAgent`/`ServerRuntime` are tested at the Aeron level in task 11 (TC-3.1, 3.3, 3.10, 3.13), because the test needs the gateway too, in the `auction-e2e` module.
  - _Requirements: 1.4, 1.5, 3.2, 3.3, 3.6, 4.12_
  - Done: TC-1.5–1.7 failed (skeleton returned nulls) → pass; ServerAgent/ServerRuntime/ServerMain + shaded auction-server.jar; smoke: jar starts and stops cleanly on SIGTERM; full suite 298 tests green

- [x] 7. Parse and validate FE commands (JSON)
  - Tests: TC-5.3, TC-5.4, TC-5.12, TC-5.13, TC-5.14, TC-5.15, TC-5.16, TC-5.17, TC-5.18
  - RED: `auction-gateway/src/test/java/com/example/auction/gateway/command/FeCommandParserTest.java`. Expected failure: the `parse` skeleton returns null, so valid cases fail on their assertions, and invalid cases fail because no `ValidationException` is thrown.
  - GREEN: `FeCommand` (sealed), `FeCommandParser` (Jackson tree, `isIntegralNumber` + `canConvertToLong`), `ValidationException` (carries `requestId` when available).
  - REFACTOR: gather the field-reading helpers in one place.
  - _Requirements: 5.2, 5.5, 5.6_
  - Done: TC-5.3, 5.4, 5.12–5.18: 20/20 failed (parse returned null) → pass. One test bug fixed (removing the last JSON field left a trailing comma, so the failure was 'invalid JSON' instead of 'missing field'); production code unchanged. Added a check that requestId is kept on error. Full suite 318 tests green

- [x] 8. Pending request table and timeout
  - Tests: TC-5.20, TC-5.21
  - RED: `auction-gateway/src/test/java/.../core/PendingRequestsTest.java`. Expected failure: `expire` always returns empty.
  - GREEN: `PendingRequests`, `PendingRequest` (`Long2ObjectHashMap` from Agrona, correlation is a sequence counter).
  - _Requirements: 3.4, 5.7_
  - Done: TC-5.20, 5.21 (+ drainAll) failed (skeleton) → pass; full suite 321 tests green

- [x] 9. Decode server messages and build JSON for the FE
  - Tests: TC-2.9, TC-5.26, TC-5.10
  - RED:
    - `auction-gateway/src/test/java/.../aeron/GatewayAdapterTest.java`: encodes with the real SBE codec and records listener calls. Expected failure: the listener is never called.
    - `.../json/ReplyJsonTest.java`: expected failure, the JSON still contains winner fields that are null.
  - GREEN: `ServerMessageListener`, `GatewayAdapter`, `ReplyJson`.
  - _Requirements: 2.1, 2.4, 5.3, 5.4_
  - Done: TC-2.9, 5.26, 5.10 (+ LOT_CLOSED with a winner) failed (listener never called / JSON '{}') → pass; full suite 325 tests green

- [x] 10. `GatewayBridge`: route FE ↔ Server
  - Tests: TC-3.9, TC-3.11, TC-3.12, TC-5.5, TC-5.6, TC-5.7, TC-5.8, TC-5.9, TC-5.11, TC-5.19, TC-5.22, TC-5.23, TC-5.24, TC-5.27, TC-P5
  - RED: `auction-gateway/src/test/java/.../core/GatewayBridgeTest.java` and `GatewayBridgePropertyTest.java`, with `FakeMqttPort`, `CapturingSink`, `CachedEpochClock`. Expected failure: the bridge skeleton publishes nothing.
  - GREEN: `GatewayBridge`, `RequestEncoder`, `InboundCommand`, `MqttPort`.
  - REFACTOR: one method handles "complete pending → publish reply" for the 3 response types.
  - _Requirements: 3.4, 3.5, 3.7, 5.2–5.8_
  - Done: 13 unit + 50 property (TC-P5) failed (skeleton publishes nothing); TC-5.24 passed against the skeleton since it only asserts silence → all pass. Found a gap: an invalid bidderId would get a reply on an invalid topic → added TC-5.27 (RED: published an ERROR) → fixed by dropping with a log. Full suite 389 tests green

- [x] 11. Gateway agent and Aeron RPC over real UDP
  - Tests: TC-1.8, TC-1.9, TC-3.1, TC-3.3, TC-3.5, TC-3.10, TC-3.13
  - RED:
    - `auction-gateway/src/test/java/.../GatewayConfigTest.java`. Expected failure: the skeleton returns default zero values.
    - `auction-e2e/src/test/java/com/example/auction/e2e/AeronRpcIT.java`, using `ServerRuntime` + `GatewayRuntime` (with `FakeMqttPort` injected, free UDP ports). Expected failure: the `GatewayAgent` skeleton never reaches READY, so the Awaitility wait times out.
  - GREEN:
    - `GatewayConfig`.
    - `GatewayAgent`: connection state machine; `ManyToOneConcurrentArrayQueue`; detects disconnects and reconnects.
    - `GatewayRuntime` (`GatewayMain` + shaded jar moved to task 12, since they need `PahoMqttPort`).
    - Fix `ServerAgent` if the IT exposes reconnect problems, for example the server needing to replace its publication when a new `ConnectRequest` arrives.
  - REFACTOR: check that nothing in `doWork` blocks (no `while` loops waiting on a connection).
  - _Requirements: 1.4, 1.5, 3.1, 3.3, 3.4, 3.6, 3.7_
  - Done: TC-1.8, 1.9 failed (skeleton) → pass. Process deviation: GatewayAgent was written before AeronRpcIT, so RED for TC-3.1/3.3/3.5/3.10/3.13 was not seen first; made up for it by mutation: never-READY agent → 5/5 IT fail, no disconnect detection → TC-3.13 fails. Also fixed: shade replaced the server's main artifact (duplicate classes on the e2e classpath) → outputFile; focused IT command needs -Dfailsafe.failIfNoSpecifiedTests=false. Full suite 396 tests green (5 IT)

- [x] 12. EMQX bridge using Paho, plus docker-compose
  - Tests: TC-5.1, TC-5.2, TC-5.25
  - RED: `auction-gateway/src/test/java/.../mqtt/PahoMqttPortIT.java` (Testcontainers `emqx/emqx:5.10.x`; kicks the client through the REST API with `admin/public` → API key / basic auth as described in the EMQX 5 docs). Expected failure: the `PahoMqttPort` skeleton neither connects nor delivers, so Awaitility times out.
  - GREEN:
    - `PahoMqttPort` (`MqttAsyncClient`, auto-reconnect, `connectComplete` → subscribe, publish QoS 1).
    - Wire it into `GatewayRuntime`.
    - `docker-compose.yml` with EMQX on 1883/8083/18083, using the same image tag as the IT.
  - _Requirements: 5.1, 5.9, 7.1_
  - Done: TC-5.1, 5.2, 5.25 failed (skeleton never subscribes: ConditionTimeout) → pass on EMQX 5.10.6 (Testcontainers). Test-helper fix: the EMQX REST API needs HTTP/1.1 (JDK HttpClient h2c upgrade → EOF). Mutant 'no resubscribe on reconnect' → TC-5.25 fails. Also GatewayMain + shaded auction-gateway.jar + docker-compose.yml. Full suite 399 tests green

- [x] 13. Serve static FE from the gateway
  - Tests: TC-7.4, TC-7.5, TC-7.6, TC-7.7
  - RED: `auction-gateway/src/test/java/.../http/StaticFileServerTest.java` (port 0, `java.net.http.HttpClient`). Expected failure: the skeleton returns 404 for every path.
    - Also add minimal `frontend/index.html`, `frontend/js/app.js` (placeholder), and the `<resource>` config copying `../frontend` → `web/` excluding `test/**`.
  - GREEN: `StaticFileServer` (content type by file extension, path normalization, rejects `..`); start/stop in `GatewayRuntime`.
  - _Requirements: 7.3, 6.8_
  - Done: TC-7.4–7.7: 6/6 failed (skeleton: connection refused, frontend not packaged) → pass; StaticFileServer started and closed in GatewayRuntime; jar contains web/ without test/. Full suite 405 tests green

- [x] 14. Pure FE logic (`auction-state.js`)
  - Tests: TC-6.1, TC-6.2, TC-6.3, TC-6.4, TC-6.5, TC-6.6, TC-6.7, TC-6.8, TC-6.9, TC-6.10, TC-6.11
  - RED: `frontend/test/auction-state.test.mjs`. Expected failure: the exported functions are empty skeletons, so assertions fail.
  - GREEN: `frontend/js/auction-state.js` (ES module, no DOM access): `applySnapshot`, `applyEvent`, `suggestedBid`, `remainingMs`, `canBid`, `errorMessageVi`, `formatVnd`, `loadOrCreateIdentity`.
  - _Requirements: 6.1–6.6_
  - Done: TC-6.1–6.11 (+ formatVnd): 11/12 failed (empty module); TC-6.11 passed against the skeleton (returned state unchanged) → 12/12 pass; mvn verify green (405) + node 12 pass

- [x] 15. Complete UI and end-to-end flow
  - Tests: TC-7.1, TC-7.2, TC-7.3
  - RED: `auction-e2e/src/test/java/.../AuctionE2EIT.java` (EMQX Testcontainers + both runtimes, 2 Paho clients acting as FEs). Expected failure: whatever the earlier tasks have not wired yet (for example `GatewayRuntime` not connecting `PahoMqttPort` to the bridge/queue). If everything already passes, record "behavior already exists" and check the test by temporarily cutting the publish to `auction/events`.
  - GREEN:
    - Fix the wiring.
    - Complete `frontend/index.html`, `css/style.css`, `js/app.js`: MQTT.js over CDN; connect/subscribe/snapshot on every `connect`; render lots, countdown, bid form, feed, toast, "Mất kết nối" (disconnected) badge.
  - _Requirements: 7.2, 6.1–6.5, 6.7, 6.8, 5.3, 5.5_
  - Done: TC-7.1–7.3 passed immediately (everything was already wired = behavior already exists); test confirmed by mutation: removing the auction/events broadcast → TC-7.1 fails (ConditionTimeout). Full UI done (index.html, style.css, app.js with MQTT.js 5.17.0 over CDN). Full suite 408 JVM tests + 12 node tests green

- [x] 16. Final verification
  - From a clean state: `./mvnw clean verify && node --test 'frontend/test/**/*.test.mjs'` all pass, 0 skipped (TC-1.1).
  - TC-1.2: `./mvnw -pl auction-server dependency:tree` and `-pl auction-gateway` do not contain each other.
  - TC-1.3: generated codecs exist only in `target/generated-sources/sbe`.
  - TC-1.4: `java -jar` both jars, check the "started" log, stop with Ctrl+C cleanly.
  - 7.1: `docker compose up -d`, then `nc -z localhost 1883 && nc -z localhost 8083`.
  - Manual checklist for 6.x in test-plan.md ("Not automated").
  - Review 4.12: `AuctionBook` is only called from the agent thread.
  - Each TC in test-plan.md maps to a passing test or a recorded check.
  - Write `README.md` (how to run: compose → server → gateway → open `http://localhost:8080`).
  - Done: clean verify: 408 JVM tests (Surefire + 11 IT) + 12 node tests, 0 skipped. TC-1.2: the server/gateway dependency trees only contain auction-protocol. TC-1.3: codecs only in target/generated-sources/sbe. TC-1.4: both jars start (gateway READY, MQTT subscribed, GET / 200); server stops cleanly on SIGTERM (checked in task 6); the gateway jar was left running for the user. 7.1: docker compose up, 1883/8083 open. 4.12 review OK. Manual 6.x: Chrome extension not connected, so it was replaced by an MQTT-over-WebSocket smoke test against the real stack: snapshot on join, broadcast to the other tab in 26 ms, rejection visible only to the sender, anti-sniping extended=true, lot closed (server log). DOM rendering, the 'Mất kết nối' (disconnected) badge and resubscribe in the browser have NOT been checked by eye. README.md added
