# Implementation Plan: OSRS Merch Plugin v1

**Branch**: `001-osrs-merch-plugin-v1` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `specs/001-osrs-merch-plugin-v1/spec.md`, plus `PRD.html` and `PLAN.html` (repo root, source of truth).

## Summary

Build a RuneLite Plugin Hub plugin that ranks Grand Exchange flips by realistic, after-tax, fill-adjusted profit sized to the player's capital, tracks the player's own flips and buy limits, and shows per-item history on demand.

Technical approach (PLAN.html §1-§5): a pure-Java core (`data/`, `engine/`, and the pure part of `flips/`) with no `net.runelite` imports, fully unit-tested against recorded OSRS Wiki API fixtures, wrapped by a thin RuneLite layer (`MerchPlugin`, `MerchConfig`, `ui/`). Price data lives in an immutable `MarketSnapshot` swapped through an `AtomicReference`; all network, disk and ranking work runs on the injected single-threaded `ScheduledExecutorService`; Swing updates go through `SwingUtilities.invokeLater`. Delivery follows the six phases in spec "Delivery Phases" / PLAN §6 in order.

## Technical Context

**Language/Version**: Java, bytecode target 11 (`options.release = 11`); Gradle wrapper run on JDK 22 via `scripts/dev.sh`.

**Primary Dependencies**: RuneLite client (`compileOnly`, version read from `../runelite/gradle.properties`, currently 1.13.11-SNAPSHOT, never hardcoded). Injected at runtime: `OkHttpClient` (OkHttp 3.14.9 as shipped by RuneLite), `Gson` (2.8.5), `ScheduledExecutorService` (single thread), `ItemManager`, `ConfigManager`, `ClientToolbar`, `Notifier`, `Client`, `ClientThread`. Lombok 1.18.30 (`compileOnly` + annotation processor).

**Storage**: Local JSON files only. Public price cache in `RUNELITE_DIR/osrs-merch/cache/`; per-account player data in `RUNELITE_DIR/osrs-merch/<accountHash>/account.json`. Non-identifying settings in `ConfigManager` group `osrsmerch`. See [contracts/account-store.md](./contracts/account-store.md).

**Testing**: JUnit 4.12. Test-scope only: `com.squareup.okhttp3:mockwebserver:3.14.9` (matches RuneLite's OkHttp). Recorded fixtures in `src/test/resources/fixtures/`. UI verified manually in the dev client against [quickstart.md](./quickstart.md).

**Target Platform**: RuneLite desktop client (Windows/macOS/Linux), distributed via the Plugin Hub.

**Project Type**: Desktop client plugin (single Gradle project).

**Performance Goals**: Rank the full ~4.7k-item snapshot in < 50 ms; first ranked suggestion < 3 s after login; detail view charts < 1 s.

**Constraints**: Never block the client thread or EDT; plugin heap < 30 MB; ≤ ~2 requests/min steady state to the Wiki API (bulk endpoints only); information only (no GE automation); no player data leaves the machine; no runtime dependencies beyond the client; no reflection/JNI.

**Scale/Scope**: 4,682 catalogue items (516 with no buy limit), ~4,559 priced in `/latest`, ~3,067 in `/1h`; up to 8 GE slots; one active account at a time, any number of accounts on disk.

All Technical Context items are resolved; see [research.md](./research.md) for the decisions behind them (no NEEDS CLARIFICATION remain).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design (below).*

| Principle | Gate | Pre-design | Post-design |
|-----------|------|-----------|-------------|
| I. Plugin Hub Compliance | Java 11 target; only injected OkHttp/Gson/executor; no new runtime deps; Java2D charts; no reflection/JNI; README discloses data source; licence file | PASS | PASS. Only test-scope `mockwebserver` added. LICENSE + README are Phase 6 tasks (PLAN Phase 0 listed them but they are absent from the repo; FR-062). |
| II. Information Only | No GE widget writes, input injection, menu swaps, cross-player coordination | PASS | PASS. Plugin only reads `GrandExchangeOfferChanged` and `ItemContainerChanged`; no menu or widget code. |
| III. Pure, Test-First Core | `data/`, `engine/` free of `net.runelite`; fixtures + MockWebServer; `GeTax`/`OpportunityEngine` test-first, table-driven; flip pairing tested with synthetic sequences | PASS | PASS. `FlipTracker` and `FlipStore` are also pure (own `OfferUpdate` value); the RuneLite adapter is a few lines in `MerchPlugin`. Tax constants + exempt set only in `GeTax`. |
| IV. Never Block the Client | I/O on injected executor; UI via `invokeLater`; `AtomicReference` snapshots; no locks on hot paths; < 50 ms, < 30 MB | PASS | PASS. Flip state is confined to the single executor thread; readers see immutable published views. Ranking also runs on the executor. `shutDown` (EDT) submits the final save without waiting; the exit-time save is awaited only by RuneLite's shutdown thread through `ClientShutdown.waitFor` (see Threading). |
| V. Polite, Resilient API Use | Descriptive UA; bulk only; ≤ ~2 req/min; pause when not needed; backoff 1→10 min; cached data with age; no other sources | PASS | PASS. Budget: 60 `/latest` + 12 `/1h` per hour = 1.2 req/min; `/timeseries` only on detail open, cached 5 min. |
| VI. Local-Only Player Data | Per-account JSON under `RUNELITE_DIR/osrs-merch/<accountHash>/`; requests carry only item ids/query params; credentials never read | PASS | PASS. Manual capital is kept in the local account file, not `ConfigManager` (RuneLite config can sync to RuneLite's servers). |
| VII. Simplicity | Every type/option traces to an FR or PLAN task | PASS | PASS. Types beyond PLAN §2 (each traced): `MarketSnapshot`, `HourlyVolumes`, `RankingSettings`, `MarginAlerts`, `OfferUpdate`, `FlipsPanel`. |

No violations; Complexity Tracking is empty.

## Project Structure

### Documentation (this feature)

```text
specs/001-osrs-merch-plugin-v1/
├── plan.md              # This file
├── research.md          # Phase 0 decisions
├── data-model.md        # Phase 1 entities, fields, rules, state transitions
├── quickstart.md        # Phase 1 validation guide (per delivery phase)
├── contracts/
│   ├── wiki-prices-api.md   # Consumed OSRS Wiki endpoints, request rules, parsing
│   ├── config.md            # MerchConfig keys (user-facing settings)
│   ├── account-store.md     # Local JSON file formats (account + price cache)
│   └── panel-ui.md          # Side panel layout and behaviour contract
├── checklists/requirements.md
└── tasks.md             # Created by /speckit-tasks (not by this command)
```

### Source Code (repository root)

```text
src/main/java/com/osrsmerch/
├── MerchPlugin.java              # @PluginDescriptor; wiring, scheduling, RuneLite event adapters
├── MerchConfig.java              # @ConfigGroup("osrsmerch"), see contracts/config.md
├── data/                         # pure Java, no net.runelite
│   ├── WikiPriceClient.java      # HTTP: mapping, latest, 1h(?timestamp), timeseries; UA; null-safe parsing
│   ├── PriceRepository.java      # AtomicReference<MarketSnapshot>, due-time poll + backoff, disk cache, timeseries cache
│   └── model/
│       ├── ItemMeta.java
│       ├── PricePoint.java
│       ├── VolumeWindow.java
│       ├── HourlyVolumes.java
│       ├── MarketSnapshot.java
│       └── Timeseries.java       # + TimeseriesPoint (nested)
├── engine/                       # pure Java, no net.runelite
│   ├── GeTax.java                # 2%, floor, 5M cap, <50 gp, exempt id set
│   ├── OpportunityEngine.java    # snapshot + settings + bought-in-window → List<Opportunity>
│   ├── Opportunity.java
│   ├── RankingSettings.java      # capital, slots, fill share, filters, staleness, sort
│   └── MarginAlerts.java         # favourite threshold crossing (FR-044)
├── flips/                        # pure Java, no net.runelite
│   ├── OfferUpdate.java          # plugin-side copy of a GE slot state
│   ├── FlipTracker.java          # slot diff → trades → FIFO flips, 4h limit windows, summaries
│   └── FlipStore.java            # JSON per account hash, atomic writes
└── ui/                           # Swing, may use RuneLite UI APIs
    ├── MerchPanel.java           # PluginPanel root: inputs, tabs, footer
    ├── FilterBar.java
    ├── OpportunityTable.java     # compact ranked rows (+ pinned favourites)
    ├── FlipsPanel.java           # realized profit + buy-limit timers
    └── ItemDetailPanel.java      # Java2D sparklines from timeseries

src/test/java/com/osrsmerch/
├── MerchPluginTest.java          # existing dev-client launcher
├── data/WikiPriceClientTest.java
├── data/PriceRepositoryTest.java
├── engine/GeTaxTest.java
├── engine/OpportunityEngineTest.java
├── engine/MarginAlertsTest.java
├── flips/FlipTrackerTest.java
└── flips/FlipStoreTest.java

src/test/resources/fixtures/      # recorded real responses (Phase 1)
├── mapping.json  latest.json  1h.json  1h-prev1.json  1h-prev2.json  1h-prev3.json
├── timeseries-2-5m.json  timeseries-2-24h.json
└── latest-nulls.json             # hand-trimmed slice with null sides
```

**Structure Decision**: Single Gradle project, package root `com.osrsmerch`, layout from PLAN.html §2, with the extra types listed in the Constitution Check (each traced to an FR). `flips/` is entirely pure Java: the RuneLite-to-`OfferUpdate` mapping lives in `MerchPlugin`, so `FlipTracker` tests need no client mocks. Repo-root additions in Phase 6: `README.md`, `LICENSE` (BSD-2-Clause, as RuneLite and the example plugin use).

## Design Overview

### Threading

| Work | Thread | Hand-off |
|------|--------|----------|
| Read `GrandExchangeOffer`, item containers, game state, account hash | Client thread | Copy into plain values (`OfferUpdate`, coin totals), captured by an `executor.execute(...)` lambda |
| HTTP, disk reads/writes, ranking, flip tracking, alert checks | Injected `ScheduledExecutorService` (one thread, shared by plugins) | Publish immutable results via `AtomicReference`, then `SwingUtilities.invokeLater` |
| Panel rendering, input handling, `javax.swing.Timer` callbacks | EDT | User changes are written to config or copied into an `executor.execute(...)` lambda; EDT never ranks or does I/O. Timer callbacks run on the EDT and only re-render UI from already published values |

All mutable plugin state (`PriceRepository` internals, `FlipTracker`, alert arming, and the capital fields: manual, inventory and bank values) is confined to the executor thread, so no locks are needed (Constitution IV). Capital values are never written from the EDT or client thread: the manual value typed on the EDT and the detected totals read on the client thread are copied into the `executor.execute(...)` lambda, which assigns the field and re-ranks. `shutDown` runs on the EDT (`PluginManager.stopPlugin`), so it only submits the final account save to the executor and never waits on the returned future. On client exit RuneLite does not call `shutDown`: `ClientUI.shutdownClient` posts `ClientShutdown` and then exits, so the plugin also has `@Subscribe public void onClientShutdown(ClientShutdown e)` calling `e.waitFor(executor.submit(this::saveNow))`; RuneLite waits on that future from its own "RuneLite Shutdown" thread (up to 10 s for all consumers), never from the EDT or the client thread. `saveNow` logs failures at WARN without the account hash or path. Requests use the synchronous OkHttp `execute()` on that thread (Constitution IV says I/O on the executor); payloads are small and few.

### Refresh schedule (PLAN §5, FR-002..FR-008)

- `PriceRepository.poll(now)` is called by a fixed-delay task every 10 s while polling is active. It decides what is due; ticks that have nothing due make no request.
- Due rules: `/mapping` when cache missing or ≥ 24 h old; `/latest` every 60 s; `/1h` every 5 min, plus backfill of any missing buckets among the last 4 hours (4 calls on a cold start, fewer with a warm cache).
- First publish: a cold `poll()` publishes as soon as `/latest` and the current `/1h` succeed (SC-001) and returns; the missing backfill buckets stay due immediately, so the plugin's tick calls `poll()` again after re-ranking and re-ranks once more when the backfill publishes (`while (poll()) rerank();`, at most two publishes per tick).
- Per-endpoint backoff on failure: 1, 2, 4, 8, 10, 10 ... minutes; reset on success.
- Network timeouts: the HTTP client is built from the injected client with `newBuilder()` and short timeouts (connect 3 s, read 5 s, call 5 s), so a dropped connection blocks the shared executor for at most ~5 s. After the first network failure in a tick (connect error or timeout: an `IOException` that is not an HTTP status), the remaining endpoints of that tick are skipped; the failed endpoint backs off as usual and the skipped ones stay due for a later tick.
- Polling active = logged in AND auto-refresh on AND (panel visible OR margin alerts armed). Otherwise the task is cancelled. Manual refresh button forces `/latest` + `/1h` once (respecting backoff).
- Startup: load disk cache first (snapshot marked `fromCache`), publish it, then poll.

### Ranking (PLAN §4, FR-010..FR-018)

Exactly the PLAN §4 pseudo-code, with the confidence factor fixed in [research.md](./research.md#r5-confidence-factor) and [data-model.md](./data-model.md#opportunity):
`confidence = ageFactor × spreadFactor`, `ageFactor = 1 − 0.5 × min(age, maxStaleness) / maxStaleness` (1.0 → 0.5), `spreadFactor = min(1, 2 × avgSpread4h / spread)` when `avgSpread4h > 0`, else 1. Ties are broken by a per-refresh shuffle before a stable sort. Top 50 rows.

- **Deviation from PLAN §4**: PLAN writes `confidence(age, vol4h, spreadVsHourAvg)`. v1 leaves `vol4h` out of the confidence factor: liquidity already limits the result through expected fill (quantity) and the min-volume filter, so adding it to confidence would count it twice (research R5).
- **Offline data**: when the snapshot is offline (`fromCache`, or the latest `/latest` attempt failed), the max-staleness exclusion is skipped and every row is flagged stale/offline (FR-012, FR-050). Margin alerts are not evaluated from offline data or prices older than max staleness (FR-044).
- **No capital**: with no manual value and nothing detected (e.g. before login), ranking returns no rows and the panel shows "Enter capital or log in." (`EmptyReason.NO_CAPITAL`).

### Flip tracking (FR-030..FR-038)

Slot-state diff against the last stored state of the same offer (stored per account, so it survives restarts). Login replays of an unchanged offer produce delta 0; offline fills since the last session produce a real positive delta. Unknown prior state during the login burst is taken as a baseline (no fill counted). FIFO lots per item; each lot consumption yields one `Flip`. Lots and flips keep gp totals (from the offer's `spent`), not unit prices, so realized profit = sell total − tax − buy total with buy and sell totals exact; tax is computed per unit on the average sell price, so it may differ from the in-game tax by a few gp on mixed-price fills (data-model Flip); unit prices are display only. "Session" profit counts from the most recent login. Details in [data-model.md](./data-model.md#flip-tracking).

## Phase Mapping (delivery order preserved)

| Phase | Deliverables in this design | Verify (from PLAN §6 / spec) |
|-------|------------------------------|-------------------------------|
| 1 Data layer | fixtures, `model/*`, `WikiPriceClient`, `PriceRepository` (snapshot, disk cache, poll/backoff, timeseries cache), mockwebserver test dep | Fixture parsing (4,682 items, nulls), 403/5xx/timeout paths, timeout aborts the rest of the tick, request-schedule test; one manual live smoke call that also checks `/latest` timestamps are recent |
| 2 Engine | `GeTax`, `RankingSettings`, `Opportunity`, `OpportunityEngine` (test-first) | Table-driven tax + sizing tests; full-fixture rank < 50 ms |
| 3 Panel MVP | `MerchConfig` keys, `MerchPanel`, `FilterBar`, `OpportunityTable`, footer/error state, capital detection, nav button, polling lifecycle | quickstart Phase 3 checklist |
| 4 Flips + limits | `OfferUpdate`, `FlipTracker`, `FlipStore`, `FlipsPanel`, account switching, remaining-limit input to engine | Synthetic sequence tests (partial, cancel, replay, FIFO, multi-account); real cheap buy+sell |
| 5 History + watchlist | timeseries fetch/cache, `ItemDetailPanel`, favourites pinning, `MarginAlerts` + `Notifier` | Detail < 1 s, cache hit on reopen; alert fires once per crossing |
| 6 Hardening | offline-mode verification, memory check, `README.md`, `LICENSE`, Hub readiness review | quickstart Phase 6 checklist (no Hub PR) |

## Risks and open items for implementation

- **Wiki API v2**: the Wiki now documents a v2 API (`/api/v2/osrs`, `/timeseries?lookback=`) and says v1 "may be removed". v1 is live and is what the task specifies, so v1 is used; the base URL lives in one constant in `WikiPriceClient` and avg-price fields are parsed as `double` so a later v2 move is a contained change. Fixture recording (T003) checks that `/latest` timestamps are recent; if v1 data has stopped updating, the v2 move becomes required before Phase 2. See research R2.
- **Sell `spent` semantics**: whether `GrandExchangeOffer.getSpent()` on a sell is gross (pre-tax) must be confirmed with a real sell in Phase 4 (quickstart step). Design assumes gross and applies `GeTax`.
- **Exempt list variants**: the Wiki list is name-level ("Energy potion", "Varrock teleport"). Resolved ids are in research R1; re-verify at implementation per FR-010.

## Complexity Tracking

No Constitution violations to justify.
