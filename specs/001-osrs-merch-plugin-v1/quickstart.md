# Quickstart: validating OSRS Merch v1

How to prove each delivery phase works. Formulas and shapes are in [data-model.md](./data-model.md) and [contracts/](./contracts/); this guide only lists what to run and what to expect.

## Prerequisites

- Local RuneLite clone at `../runelite`, published with `scripts/dev.sh sync` (once, and after it changes version).
- JDK 22 available (`scripts/dev.sh` pins it; raw Gradle: `JAVA_HOME=$(/usr/libexec/java_home -v 22) ./gradlew ...`).
- For in-client checks: a Jagex account that can log into the dev client (`scripts/dev.sh creds` if login gives 401). Close any other client on that account.

## Every change

```bash
scripts/dev.sh build        # compile + all unit tests; must be green
```

Static checks (Constitution I, III):

```bash
grep -rn "import net.runelite" src/main/java/com/osrsmerch/{data,engine,flips}   # expect no output
grep -rnE "java\.lang\.reflect|\bnative\b" src/main/java                          # expect no output
JAVA_HOME=$(/usr/libexec/java_home -v 22) ./gradlew dependencies --configuration runtimeClasspath   # expect no project dependencies
```

## Phase 1: Data layer

| Check | How | Expected |
|-------|-----|----------|
| Fixture parsing | `scripts/dev.sh build` (`WikiPriceClientTest`) | 4,682 mapping items; nulls in `latest-nulls.json` parsed as missing sides; `/1h` timestamp read |
| Failure paths | `WikiPriceClientTest` / `PriceRepositoryTest` with MockWebServer | 403, 500, timeout → exception, snapshot unchanged, backoff 1→2→4→8→10→10 min; a no-response timeout ends the poll tick after one request (remaining endpoints skipped, still due later) |
| Request budget | `PriceRepositoryTest` with fake clock over 1 simulated hour | ≤ 72 requests after warm-up (60 latest + 12 1h); only bulk paths; every request has the plugin UA and no extra query params |
| Disk cache | `PriceRepositoryTest` with temp dir | mapping reused when < 24 h; latest/hourly reload with original age and `fromCache = true` |
| Live smoke (once, manual) | a throwaway test or jshell call to `/latest` with the plugin UA | HTTP 200, ~4.5k items, newest `highTime`/`lowTime` within 10 min of now (v1 data still updating) |

## Phase 2: Engine

| Check | Expected |
|-------|----------|
| `GeTaxTest` (table-driven) | 49 → 0; 50 → 1; 1,000,000 → 20,000; 999 → 19; 300,000,000 → 5,000,000; exempt id (13190) → 0 |
| `OpportunityEngineTest` | high 1,000,000 / low 950,000 → tax 20,000, profit 30,000, ROI ≈ 3.16%; qty capped by each of buy limit, capital, fill; staleness and each filter exclude; qty 0 excluded; sort keys; seeded tie shuffle |
| Timing | rank full fixture snapshot < 50 ms (after one warm-up run) |

## Phase 3: Panel MVP (dev client)

Run `scripts/dev.sh run` (or `scripts/dev.sh start`). Client log shows `OSRS Merch started`.

1. Log in, open the OSRS Merch panel. **Expect** ranked rows within 3 s (SC-001); footer `Prices: <age> ago · live`.
2. Type capital `10m`, slots `8`. Pick 3 rows and recompute buy/sell/tax/profit/ROI/qty/potential by hand from the row tooltip values. **Expect** exact match (SC-003).
3. Clear capital with coins in the inventory. **Expect** source `detected (bank not seen yet)`; open the bank, **expect** source `detected` and the total to include bank coins + 1,000 × platinum tokens.
4. Set min ROI 2% and membership F2P; sort by Volume. **Expect** only F2P rows with ROI ≥ 2%, ordered by volume.
5. Leave the panel open 2+ minutes while moving in game. **Expect** footer age resets each minute, no stutter.
6. Slots `0` → "All GE slots are in use."; capital `1` → "Capital too low for any suggestion."
7. Log out with the capital field empty. **Expect** "Enter capital or log in." and source `none`; type `10m` **expect** rows again (not saved to any account).

## Phase 4: Flips and buy limits

Automated (`FlipTrackerTest`, `FlipStoreTest`): partial fill then cancel (40 of 100 counted); login replay of unchanged offers (no trade); offline fill (delta counted once); FIFO 50@1,000 + 50@1,050 vs sell 60 → two flips; buy 100@1,000 / sell 100@1,100 → profit 7,800; limit window 500 with 300 bought → remaining 200; window expiry; two account hashes isolated; save/load round trip; corrupt file renamed.

Manual:
1. Buy a cheap item (e.g. 100 of a ~100 gp item) and sell it. **Expect** one flip in the Flips tab with profit = sell total − tax − buy total. **Also confirm** whether `spent` on the sell offer was gross (pre-tax): compare the coins collected with the logged trade (research R8).
2. **Expect** the item's limit window to show `100 / <limit>` and a countdown; its recommended qty in Opportunities drops accordingly.
3. Restart the client and log in. **Expect** same flips, window and countdown; no new trades from the login replay.

## Phase 5: History and watchlist

1. Click a row. **Expect** four sparklines within 1 s (SC-007). Back, reopen within 5 min. **Expect** no new `/timeseries` request in the debug log.
2. Favourite two items, change sort and filters. **Expect** both pinned on top.
3. Enable `marginAlert`, set a threshold just under a favourite's current profit/unit after it was below (or test via `MarginAlertsTest`). **Expect** exactly one notification per upward crossing.
4. Block the history call (e.g. disconnect network) and open a new item. **Expect** "History unavailable", rest of the panel unaffected.

## Phase 6: Hardening

1. Run once online, close the client, block `prices.runescape.wiki` (hosts file or firewall), start again. **Expect** within 3 s cached rows with `cached - offline` warning and the real data age (SC-008), every row marked "offline", and rows still shown even if the cache is older than max staleness (30 min). Unblock; **expect** `live` without user action.
1a. Dropped connection while live: with the panel open and `live`, cut the network (disable Wi-Fi or drop packets to the host with a firewall rule, not a DNS block). **Expect** no client stutter, footer `error: ...` after the next due `/latest` (each failing tick blocks for at most ~5 s), the cached rows marked "offline", and `live` again without user action after reconnecting.
2. Delete `~/.runelite/osrs-merch/cache/` with the host still blocked. **Expect** "Price data could not be loaded. Retrying..." and no exception.
3. Memory: with the panel open for 10 min, check plugin-retained heap in a profiler (e.g. VisualVM heap dump, retained size of `com.osrsmerch.*`). **Expect** < 30 MB (SC-005).
4. Release review: `README.md` discloses the OSRS Wiki prices API, explains the formula, has screenshots; `LICENSE` present; `runelite-plugin.properties` display name "OSRS Merch"; static checks above pass. The Hub PR itself is out of scope.
