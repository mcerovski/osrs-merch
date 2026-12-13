# Research: OSRS Merch Plugin v1

Phase 0 decisions for [plan.md](./plan.md). Each entry: Decision, Rationale, Alternatives considered. Facts marked "verified" were checked on 2026-12-13 against the live API, the OSRS Wiki, or the local RuneLite clone (`../runelite`, 1.13.11-SNAPSHOT).

## R1. GE tax rule and exempt list

- **Decision**: `tax(itemId, sellPrice) = exempt(itemId) ? 0 : min(floor(sellPrice × 2 / 100), 5_000_000)`, with an explicit `sellPrice < 50 → 0` guard (redundant with floor, kept to mirror PRD §4 in tests). Integer math on `long` (prices can exceed 2^31). Exempt ids (resolved from `/mapping`):

  | Wiki entry | Item id(s) |
  |------------|-----------|
  | Old school bond | 13190 |
  | Energy potion | 3008 (4), 3010 (3), 3012 (2), 3014 (1) |
  | Bronze / Iron / Steel arrow | 882, 884, 886 |
  | Bronze / Iron / Steel dart | 806, 807, 808 |
  | Mind rune | 558 |
  | Bass, Bread, Cake, Cooked chicken, Cooked meat, Herring, Lobster, Mackerel, Meat pie, Pike, Salmon, Shrimps, Tuna | 365, 2309, 1891, 2140, 2142, 347, 379, 355, 2327, 351, 329, 315, 361 |
  | Ardougne / Camelot / Falador / Kourend castle / Lumbridge / Varrock teleport, Teleport to house (tablets) | 8011, 8010, 8009, 28790, 8008, 8007, 8013 |
  | Civitas illa fortis teleport | 28824 |
  | Games necklace(8), Ring of dueling(8) | 3853, 2552 |
  | Chisel, Gardening trowel, Glassblowing pipe, Hammer, Needle, Pestle and mortar, Rake, Saw, Secateurs, Seed dibber, Shears, Spade, Watering can | 1755, 5325, 1785, 2347, 1733, 233, 5341, 8794, 5329, 5343, 1735, 952, 5331 |

- **Rationale**: Verified on the OSRS Wiki "Grand Exchange" page: 2% "convenience fee", rounded down, capped at 5M per item, so items under 50 gp pay 0; rate raised from 1% to 2% on 29 May 2025. The exempt list above is that page's list. Constants and the set live only in `GeTax` (Constitution III).
- **Open for implementation (FR-010)**: the Wiki lists "Energy potion" without doses; all four doses are treated as exempt. Arrows and darts are the unpoisoned base items only. Re-check the Wiki list when `GeTax` is written; a change only touches the set and its tests.
- **Alternatives**: Fetching the exempt list at runtime (rejected: a second data source, Constitution V). Floating-point percent (rejected: rounding drift).

## R2. Wiki API version and endpoints

- **Decision**: Use v1 at `https://prices.runescape.wiki/api/v1/osrs` as the task specifies: `/mapping`, `/latest`, `/1h` (+ `?timestamp=`), `/timeseries?id=&timestep=5m|24h`. Base URL is one constant in `WikiPriceClient`. Parse `avgHighPrice`/`avgLowPrice` as nullable `Double` and prices as `Long`.
- **Rationale**: Verified live: all four v1 endpoints return 200 with a descriptive UA. `/mapping` has 4,682 items (516 without `limit`); `/latest` 4,559 items; `/1h` 3,067 items plus a top-level `timestamp` (hour-aligned bucket start of the last complete hour); `/1h?timestamp=T-3600` works; `/timeseries` returns 365 points (5m ≈ 30 h, 24h ≈ 1 y). A UA of `Java/11` gets 403 (verified).
- **Risk**: The Wiki docs now describe v2 (`/api/v2/osrs`, `/timeseries?id=&lookback=24h|1y`, 2-decimal averages, data from Jagex since 30 Sep 2026) and say v1 "may be removed". Moving to v2 later changes the base constant and the timeseries query only; parsing already accepts decimals. Because v2 data comes from a new source, fixture recording (T003) checks that the newest `/latest` timestamps are within minutes of recording time; if v1 has stopped updating, the v2 move is required before Phase 2.
- **Recorded finding (T003)**: Bare `/1h` is stale (served a bucket ~149 min old at recording time) while `/1h?timestamp=<last complete hour>` is fresh; `/latest` and `/5m` are fresh, so v1 is not frozen. Rule: the client ALWAYS requests `/1h` with an explicit `?timestamp=` = `floor(now/3600)*3600 - 3600`; if that bucket's `data` map is empty, fall back one hour (`-7200`). The 4h backfill uses the 3 hours before the bucket that was used. The `hourly(Long)` null form (bare `/1h`) is not used by the repository.
- **Alternatives**: Ship v2 now (rejected for this phase: the task and PRD fix the v1 endpoints; switching is a spec-level change to raise separately). Jagex official API (rejected in PRD §7).

## R3. HTTP client usage and User-Agent

- **Decision**: Client built from the injected `OkHttpClient` (3.14.9 in RuneLite) with `newBuilder()` and short timeouts: connect 3 s, read 5 s, call 5 s (`WikiPriceClient.httpClient(injected)`; `newBuilder()` shares the injected client's connection pool and dispatcher). Synchronous `newCall(req).execute()` on the injected executor. A network failure (connect error or timeout: an `IOException` that is not a `PriceApiException`) aborts the remaining endpoints of that poll tick; the failed endpoint backs off (R4) and the skipped ones stay due for a later tick. Header `User-Agent: osrs-merch RuneLite plugin (github.com/mcerovski/osrs-merch)` (the plugin's public repo from `git remote`; it names the plugin, never the player). Non-2xx → `IOException` subclass carrying the status; 403 logged once at WARN as "User-Agent rejected". Responses are streamed into Gson (`body().charStream()`), never logged.
- **Rationale**: Constitution I/IV/V/VI. RuneLite's executor is `newSingleThreadScheduledExecutor` (verified, `RuneLiteModule`), so all plugin state touched there is thread-confined. That executor is shared with other plugins, so a dropped connection must not hold it for RuneLite's default timeouts on every endpoint in a row: short timeouts plus the per-tick abort bound one tick to ~5 s of blocking.
- **Alternatives**: `enqueue()` async callbacks (rejected: runs on OkHttp dispatcher threads, breaking the "I/O on the injected executor" rule and thread confinement). RuneLite's default timeouts (rejected: a dropped connection could block the shared executor for much longer per tick).

## R4. Poll scheduling and backoff

- **Decision**: One fixed-delay task (10 s) calls `PriceRepository.poll(now)`; each endpoint keeps `nextDueAt` and `failures`. Success: `nextDueAt = now + interval` (60 s latest, 5 min 1h, 24 h mapping). Failure: `nextDueAt = now + min(10 min, 1 min × 2^(failures-1))`. A cold `poll()` publishes once `/latest` and the current `/1h` succeed and returns `true`; missing backfill buckets stay due at once and are fetched by the next `poll()` call, which publishes again (the plugin runs `while (poll()) rerank();`). A network failure skips the rest of the tick (R3). The task is cancelled when polling is not needed and rescheduled when it is. `Clock` is injected for tests.
- **Rationale**: Testable with a fake clock + `MockWebServer` request count (request-budget test, Constitution V). A 10 s tick makes no request unless something is due.
- **Alternatives**: One `scheduleWithFixedDelay` per endpoint with reschedule-on-failure (rejected: three futures to manage and harder to test). Global backoff (rejected: a `/1h` failure should not delay `/latest`).

## R5. Confidence factor

- **Decision**: `confidence = ageFactor × spreadFactor`, both in (0, 1].
  - `age = max(0, now − min(highTime, lowTime))`; `ageFactor = 1 − 0.5 × min(age, maxStaleness) / maxStaleness` (1.0 when fresh, 0.5 at max staleness; older items are excluded anyway).
  - `avgSpread4h = vwAvgHigh − vwAvgLow` over the available hourly windows (volume-weighted by each side's volume); `spread = high − low`. If `avgSpread4h > 0`: `spreadFactor = min(1, 2 × avgSpread4h / spread)` (no penalty up to 2× the usual spread, 0.5 at 4×, 0.25 at 8×). Otherwise `spreadFactor = 1`.
- **Rationale**: FR-016 asks for a transparent factor penalising stale prices and margins far wider than the hourly average. Two linear/ratio terms are explainable in the README and easy to table-test. Volume is not in the factor: it already gates quantity via expected fill and the min-volume filter. This deviates from PLAN §4's `confidence(age, vol4h, spreadVsHourAvg)` signature on purpose (noted in plan.md).
- **Alternatives**: Exponential decay on age (harder to explain); including `vol4h` (double-counts liquidity); z-score of spread (needs variance data we don't keep).

## R6. Tie-breaking (FR-018)

- **Decision**: Shuffle the candidate list with a `Random` (injected; seeded in tests) before a stable sort on the active key, descending.
- **Rationale**: Equal-score items end up in random relative order per refresh; non-equal order is unaffected. O(n) extra.
- **Alternatives**: Hash of item id + time as secondary key (more code, same effect).

## R7. Capital detection (FR-021a)

- **Decision**: On `ItemContainerChanged` for `InventoryID.INV` (93) and `InventoryID.BANK` (95) (gameval), sum `coins (995)` + `1000 × platinum (13204)`. Inventory total always known when logged in; bank total known only after the bank was opened this session. Both held in memory, reset on logout/account change. Manual capital (if set) wins and is stored in the local account file, not in `ConfigManager`; before login a typed value is held in memory for this run only. All capital fields are owned by the executor thread: the client thread computes the container total and the EDT parses the typed value, and each copies its value into an `executor.execute(...)` lambda that assigns the field and re-ranks. With no manual value and nothing detected, ranking yields `EmptyReason.NO_CAPITAL` ("Enter capital or log in.").
- **Rationale**: `ConfigManager` values can sync to RuneLite's servers for logged-in RuneLite accounts, which would send capital off the machine (FR-061, Constitution VI). Ids verified in `net.runelite.api.gameval`.
- **Alternatives**: Reading containers on demand from the client thread at rank time (rejected: rank runs on the executor; events are simpler).

## R8. Flip tracking and login replays (FR-030..FR-033)

- **Decision**: Persist the last seen state per GE slot (item, side, price, total, filled, spent) in the account store. For each `OfferUpdate`:
  1. `EMPTY` while not logged in: ignored by the adapter (the client clears slots on the login screen, as the core GE plugin also handles). `EMPTY` when logged in: clear the slot.
  2. Same offer as stored (item, side, price, total equal): `delta = filled − stored.filled`, `spentDelta = spent − stored.spent`.
  3. Different or no stored offer: if the update arrives during the login burst (adapter flag: game state not yet `LOGGED_IN` or within 2 ticks of login, like core `lastLoginTick`), store as a baseline with no trade; otherwise prior filled/spent = 0.
  4. `delta > 0` → `Trade(item, side, delta, total = spentDelta, now)`. Store the new slot state.
- **Rationale**: Replay of an unchanged offer always gives delta 0 (no double count). Fills that happened while logged out show as a positive delta against the stored state and are counted once. Cancels only report what was filled.
- **gp totals, not unit prices**: buy lots keep their remaining gp cost and sells carry their gp total, so realized profit = sell total − tax − buy total exactly. When a FIFO match takes `q` of a lot's `r` remaining units, its cost share is `floor(cost × q / r)`, or the whole remaining cost when `q == r`; a sell total is split across lot portions the same way, the last portion taking the remainder. Totals therefore always add up to the coins paid and received. Unit prices (`total / quantity`) are display only.
- **Sell proceeds**: tax per flip = `quantity × GeTax.tax(item, sellTotal / quantity)`, assuming `spent` on a sell is gross. To be confirmed with a real sell in Phase 4 (quickstart). Using the average unit price for tax can differ by a few gp from per-unit rounding on mixed-price partial fills; accepted.
- **Worlds**: Tracking is skipped (adapter returns early) on non-main economies: `client.getEnvironment() != 0` or world types `DEADMAN`, `SEASONAL`, `FRESH_START_WORLD`, `BETA_WORLD`, `TOURNAMENT_WORLD`, `NOSAVE_MODE`. Their GE is separate, so Wiki prices and flips do not apply.
- **Alternatives**: Counting only `BOUGHT`/`SOLD` completions (rejected: misses partial fills and offline fills). Persisting raw trades (rejected: redundant with flips + open lots; memory).

## R9. Buy-limit windows (FR-035, FR-036)

- **Decision**: Per item `{windowStart, bought}`. A buy trade at `t`: if no window or `t ≥ windowStart + 4h`, start a new window at `t` with `bought = delta`; else `bought += delta`. `remaining = limit == null ? ∞ : max(0, limit − bought)` while the window is open. Expired windows are pruned on load and on each update.
- **Rationale**: Matches PRD/PLAN model and spec assumption ("4 hours from the first buy in the window").

## R10. Persistence format and location

- **Decision**: `RUNELITE_DIR/osrs-merch/<accountHash>/account.json` (one file per account, versioned schema) and `RUNELITE_DIR/osrs-merch/cache/{mapping,latest,hourly}.json`. Writes go to `*.tmp` then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` on the executor, debounced (at most one write per 5 s, plus one on account switch, one on plugin stop and one on client exit; `shutDown` runs on the EDT and only submits that save to the executor without waiting, and because `shutDown` is not called on client exit, `onClientShutdown(ClientShutdown e)` calls `e.waitFor(executor.submit(this::saveNow))` so RuneLite's own shutdown thread waits for it). Corrupt files are renamed `*.corrupt-<epoch>` and start empty, with a WARN log. WARN logs never include an account-hash path or the hash itself (log "account store corrupt, starting empty", not the file path).
- **Rationale**: Constitution VI and PLAN §3 (ConfigManager is not for growing histories). `RUNELITE_DIR` passed in as a `File` so `flips/` stays pure.
- **Alternatives**: RS-profile config (rejected: syncs off-machine, size). One file per concern (rejected: more write paths, no benefit at this size). Bounded wait on the save future inside `shutDown` (rejected: `shutDown` runs on the EDT, Constitution IV, and is not called on client exit).

## R11. Panel layout at 225 px

- **Decision**: `PluginPanel` is 225 px wide (verified), so FR-020's nine columns render as compact rows: line 1 icon + name (+ favourite star), line 2 `buy → sell`, line 3 `profit/unit · ROI · qty`, line 4 `potential · vol · age`; full values in a tooltip. Sorting is a combo box (score, ROI, profit/unit, volume). Two tabs via `MaterialTabGroup`: Opportunities and Flips. Detail view replaces the list with a back button.
- **Rationale**: Every FR-020 field stays visible without horizontal scrolling. RuneLite `ColorScheme`, `ItemManager.getImage` (async images) per PLAN Phase 3.
- **Alternatives**: `JTable` with nine columns (unreadable at 225 px).

## R12. Polling "needed" condition (FR-005)

- **Decision**: Active = logged in AND `autoRefresh` AND (panel visible via `PluginPanel.onActivate/onDeactivate` OR margin alerts enabled with at least one threshold set).
- **Rationale**: Flip tracking is event-driven and needs no price polling; margin alerts do. This reads "flip tracking is not running" in FR-005 as "nothing that needs fresh prices is running".

## R13. Testing dependencies

- **Decision**: `testImplementation 'com.squareup.okhttp3:mockwebserver:3.14.9'` (matches RuneLite's OkHttp 3.14.9, verified in `../runelite/libs.versions.toml` and `~/.m2`). Fixtures: full `mapping.json`, `latest.json`, four `1h` buckets, two `timeseries` files, plus a hand-trimmed `latest-nulls.json`. Recorded once in Phase 1 with the plugin UA.
- **Rationale**: Constitution III. Full fixtures are needed for the 4,682-item parse test and the < 50 ms timing test (~3 MB total in test resources only).

## R14. Detail-view history (FR-040, FR-041)

- **Decision**: On open, fetch `timeseries` with `timestep=5m` (keep points in the last 24 h) and `timestep=24h` (365 points ≈ 1 y). Cache per `(itemId, timestep)` for 5 min in `PriceRepository`. Draw four Java2D sparklines (24 h price, 24 h volume, 1 y price, 1 y volume); price lines show avg high and avg low; null points are gaps.
- **Rationale**: PLAN Phase 5, Hub dependency rule.
