# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Status

No source code yet. The project is defined by the spec in `.claude/specs/live-auction-rpc/` (`requirements.md`, `design.md`, `test-plan.md`, `tasks.md`, written in Vietnamese). Implementation follows `tasks.md` one task at a time through the `spec` skill (test first: RED → GREEN → REFACTOR, full suite green before the next task). Read the spec before changing anything, and update this file once the code exists.

`.gitignore` ignores `.claude/`, so spec files have to be committed with `git add -f .claude/specs/...`.

## What this is

A Maven port of the Aeron cookbook RPC sample (`aeron-io/aeron-cookbook-code`, `aeron-core/.../aeron/rpc`), extended into a realtime **live auction**:

```
Browser --MQTT/WS--> EMQX --MQTT--> auction-gateway --Aeron UDP + SBE--> auction-server
Browser <--WS broadcast-- EMQX <--MQTT-- auction-gateway <--Aeron UDP + SBE-- auction-server
```

- `auction-server`: one Aeron agent thread owns all auction state (`AuctionBook`: bid rules, anti-sniping, lot closing). Time comes from an injected Agrona `EpochClock`.
- `auction-gateway`: the Aeron "client" from the original sample. It bridges MQTT JSON to SBE.
  - Paho callbacks only enqueue into a `ManyToOneConcurrentArrayQueue`. All logic (`GatewayBridge`, `PendingRequests`) runs on the agent thread, so it is lock-free.
  - Replies go to `auction/reply/{bidderId}`. Broadcasts go to `auction/events`.
  - It also serves `frontend/` over HTTP.
- `auction-protocol`: the SBE schema (`src/main/resources/sbe/auction-schema.xml`). Codecs are generated into `target/generated-sources/sbe` at build time and are never committed. This module also holds `MessageSink` / `AeronSender`.
- `auction-e2e`: test-only module (`*IT`). It is the only place where server and gateway run together, because those two modules must not depend on each other.
- `frontend/`: static HTML/JS with MQTT.js and no build step. Pure logic lives in `js/auction-state.js` and is tested with `node --test`.

Conventions decided in the design:
- Agents never block in `doWork`: connection setup is a non-blocking state machine.
- Correlation ids are `int64`. Money is `int64` (VND).
- Unknown `templateId` or `schemaId` is logged and skipped.

## Toolchain

- Java 25 (`release 25`, enforced), Maven via `./mvnw`, Node 24 for frontend tests, Docker for EMQX (Testcontainers and `docker compose`).
- Agrona/Aeron need these JVM flags (already in the Surefire/Failsafe argLine and `.mvn/jvm.config`; pass them yourself when running jars):
  `--add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED`

## Commands (as planned in the spec)

```bash
./mvnw verify && node --test 'frontend/test/**/*.test.mjs'        # full suite (unit *Test via Surefire, *IT via Failsafe)

# single unit test
./mvnw -q -pl <module> -am test -Dtest=<Class>#<method> -Dsurefire.failIfNoSpecifiedTests=false
# single integration test
./mvnw -q -pl <module> -am verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false -Dit.test=<Class>

docker compose up -d                                # EMQX: 1883 TCP, 8083 WS, 18083 dashboard
java <flags above> -jar auction-server/target/auction-server.jar
java <flags above> -jar auction-gateway/target/auction-gateway.jar   # then open http://localhost:8080
```

Configuration comes from env vars `AUCTION_*` (system property `auction.*` takes precedence). The full table is in `design.md`.
