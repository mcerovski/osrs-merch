# Data Model: OSRS Merch Plugin v1

Entities from [spec.md](./spec.md) "Key Entities", mapped to Java types in [plan.md](./plan.md). All value types are immutable (Lombok `@Value`, Java 11, no records). Money and prices are `long` (prices can exceed 2^31). Times are epoch seconds (`long`) at the API boundary and `Instant` inside the engine. Nullable fields are boxed and marked `?`.

## Price data (`com.osrsmerch.data.model`)

### ItemMeta (spec: Item)
| Field | Type | Source (`/mapping`) | Rules |
|-------|------|------|-------|
| id | int | `id` | unique key |
| name | String | `name` | |
| buyLimit | Integer? | `limit` | null = no limit (516 items) |
| members | boolean | `members` | missing → false |

### PricePoint (spec: Latest price)
| Field | Type | Source (`/latest` `data[id]`) | Rules |
|-------|------|------|-------|
| high | Long? | `high` | instant-buy price = flipper's sell target |
| highTime | Long? | `highTime` | epoch s |
| low | Long? | `low` | instant-sell price = flipper's buy target |
| lowTime | Long? | `lowTime` | epoch s |

Either side may be null. Items absent from `/latest` have no `PricePoint`.

### VolumeWindow (spec: Volume window, one item, one hour)
| Field | Type | Source (`/1h` `data[id]`) |
|-------|------|------|
| avgHighPrice | Double? | `avgHighPrice` |
| highVolume | long | `highPriceVolume` (missing → 0) |
| avgLowPrice | Double? | `avgLowPrice` |
| lowVolume | long | `lowPriceVolume` (missing → 0) |

### HourlyVolumes (one `/1h` bucket)
| Field | Type | Rules |
|-------|------|-------|
| bucketStart | long | top-level `timestamp`; hour-aligned |
| windows | Map<Integer, VolumeWindow> | unmodifiable |

### MarketSnapshot (spec: Market snapshot)
| Field | Type | Rules |
|-------|------|-------|
| items | Map<Integer, ItemMeta> | from mapping (fresh or cached) |
| latest | Map<Integer, PricePoint> | ids not in `items` are dropped (edge case: new item before mapping refresh) |
| hours | List<HourlyVolumes> | newest first, at most 4, only buckets within 4 h of the newest |
| latestFetchedAt | Instant? | when `/latest` data was obtained (disk-cache load keeps the original fetch time) |
| lastError | String? | message of the most recent failed refresh, null after a success |
| fromCache | boolean | true until the first successful live `/latest` this session |
| offline | boolean | true when `fromCache`, or when the most recent `/latest` attempt failed; false after a successful live `/latest`. Offline snapshots skip the max-staleness exclusion and flag every row stale/offline (FR-012, FR-050), and margin alerts are not evaluated from them (FR-044) |

Lifecycle: built only by `PriceRepository`, published via `AtomicReference.set`, never mutated. `MarketSnapshot.EMPTY` before anything loads.

### Timeseries (spec: Item history)
| Field | Type | Rules |
|-------|------|-------|
| itemId | int | |
| timestep | String | `5m` or `24h` |
| points | List<TimeseriesPoint> | ascending by timestamp; 5m trimmed to last 24 h |
| fetchedAt | Instant | cache valid for 5 min |

`TimeseriesPoint`: `timestamp long`, `avgHighPrice Double?`, `highVolume long`, `avgLowPrice Double?`, `lowVolume long`.

## Ranking (`com.osrsmerch.engine`)

### RankingSettings (spec: Ranking settings)
| Field | Type | Default | Validation |
|-------|------|---------|-----------|
| capital | long | — | ≥ 0 |
| capitalSource | enum `MANUAL`, `DETECTED`, `NONE` | — | `NONE` = no manual value and nothing detected (e.g. before login) → no ranking, `NO_CAPITAL` |
| bankKnown | boolean | — | false → panel notes bank not seen yet |
| freeSlots | int | 8 | 0..8 |
| fillShare | double | 0.10 | 0.01..1.00 (config percent 1..100) |
| minPrice / maxPrice | long | 0 / 0 (0 = no bound) | applied to `low` (buy-at) |
| minVolume4h | long | 1,000 | ≥ 0 |
| minRoi | double | 0.0 | fraction, ≥ 0 |
| membership | enum `ALL`, `MEMBERS`, `F2P` | `ALL` | |
| maxStaleness | Duration | 30 min | ≥ 1 min |
| warnAge | Duration | 10 min | < maxStaleness |
| hiddenNames | Set<String> | empty | case-insensitive exact names |
| sort | enum `SCORE`, `ROI`, `PROFIT_PER_UNIT`, `VOLUME` | `SCORE` | |
| topN | int | 50 | constant, not a setting |

### Opportunity (spec: Opportunity)
| Field | Type | Formula (PRD §4 / PLAN §4) |
|-------|------|---------|
| item | ItemMeta | |
| buyAt | long | `low` |
| sellAt | long | `high` |
| tax | long | `GeTax.tax(id, high)` |
| profitPerUnit | long | `high − tax − low` |
| roi | double | `profitPerUnit / low` |
| volume4h | long | `min(Σ highVolume, Σ lowVolume)` over `hours` |
| expectedFill | long | `floor(volume4h × fillShare)` |
| remainingLimit | Long? | `buyLimit − boughtInWindow` (≥ 0); null = unlimited |
| recommendedQty | long | `min(remainingLimit ?: ∞, floor(capitalPerSlot / low), expectedFill)` |
| potentialProfit | long | `recommendedQty × profitPerUnit` |
| ageSeconds | long | `max(0, now − min(highTime, lowTime))` |
| stale | boolean | `ageSeconds > warnAge` or `snapshot.offline` (row flag, FR-026, FR-050) |
| confidence | double | `ageFactor × spreadFactor` (research R5), in (0, 1] |
| score | double | `potentialProfit × confidence` |

`capitalPerSlot = capital / freeSlots` (integer division; freeSlots 0 → no ranking).

**Exclusion rules (in order)**: no `ItemMeta`; `high` or `low` null; hidden name; membership filter; `profitPerUnit ≤ 0`; age > maxStaleness (only when `!snapshot.offline`; offline rows are kept and flagged `stale`); price outside min/max; `roi < minRoi`; `volume4h < minVolume4h`; `recommendedQty == 0` (covers fill 0, limit used up, capital too low).

**Panel states derived from inputs (not exclusions)**, `OpportunityEngine.EmptyReason`, checked in this order: empty snapshot → `NO_DATA` "price data could not be loaded"; `freeSlots == 0` → `NO_SLOTS` "all slots in use"; `capitalSource == NONE` → `NO_CAPITAL` "Enter capital or log in."; `capital == 0` or capital per slot below every candidate's `low` → `CAPITAL_TOO_LOW` "capital too low"; otherwise `FILTERED`.

**Ordering**: shuffle (per-refresh `Random`), stable sort by `sort` key desc, take `topN`.

**Favourites** use `OpportunityEngine.evaluate(itemId, ...)`, which applies the formulas but none of the filters or the qty-0 exclusion; returns empty only when the item has no `ItemMeta` or no price on one side. An empty result still renders as a pinned "no price" row (name from `items`, else `Item <id>`), FR-043.

### MarginAlerts (FR-044)
State per favourite id: `armed` (boolean, in memory only). On each refresh, for each favourite with a threshold `T` and a current `profitPerUnit m`:
- first observation: `armed = m < T`, no alert;
- `armed && m ≥ T` → alert, `armed = false`;
- `!armed && m < T` → `armed = true`.
"Margin" means after-tax profit per unit. Alerts only when the config notification is enabled.
Skipped observations: a favourite with no price, with `ageSeconds > maxStaleness`, or any favourite while `snapshot.offline` (incl. `fromCache`) is left out of `currentProfitPerUnit`; a threshold with no current value causes no alert and keeps its `armed` state (FR-044).

## Flip tracking (`com.osrsmerch.flips`)

### OfferUpdate (adapter value)
| Field | Type | From `GrandExchangeOffer` |
|-------|------|------|
| slot | int | event slot 0..7 |
| itemId | int | `getItemId()` |
| state | enum `EMPTY`, `BUYING`, `BOUGHT`, `CANCELLED_BUY`, `SELLING`, `SOLD`, `CANCELLED_SELL` | `getState()` |
| price | long | `getPrice()` |
| totalQuantity | int | `getTotalQuantity()` |
| filled | int | `getQuantitySold()` |
| spent | long | `getSpent()` |
| loginReplay | boolean | adapter: not `LOGGED_IN` yet or ≤ 2 ticks after login |

Side: buy for `BUYING/BOUGHT/CANCELLED_BUY`, sell otherwise (non-EMPTY).

### SlotState (persisted per slot)
Same fields as `OfferUpdate` minus `slot`/`loginReplay`. Null = empty/unknown.

**Slot transitions** (research R8):

| Stored | Update | Result |
|--------|--------|--------|
| any | EMPTY (logged in) | slot cleared, no trade |
| same offer, filled f0 | filled f1 > f0 | Trade(delta = f1 − f0), store |
| same offer, filled f0 | filled f1 == f0 (replay, state change, cancel) | store, no trade |
| none / different offer | loginReplay | store as baseline, no trade |
| none / different offer | live, filled f1 > 0 | Trade(delta = f1), store |
| none / different offer | live, filled 0 | store |

"Same offer" = same itemId, side, price and totalQuantity.

### Trade (spec: Trade, transient)
`itemId int`, `side BUY|SELL`, `quantity int > 0`, `total long = spentDelta` (gp actually paid or received, gross), `time Instant`. Unit price `total / quantity` is display only.

### BuyLot (open lot, persisted)
`itemId int`, `remaining int > 0`, `cost long` (gp paid for the `remaining` units), `time Instant`. Per item a FIFO queue, oldest first.

**Exact split**: taking `q` of a lot's `r` remaining units costs `q == r ? cost : floor(cost × q / r)` (long math; the product fits in `long`), and the lot keeps the rest of `cost`. A sell trade's `total` is split across the lot portions it consumes the same way, the last portion taking the remainder. Every gp paid and received is therefore assigned exactly once.

### Flip (spec: Flip, persisted)
| Field | Type | Rules |
|-------|------|-------|
| itemId | int | |
| quantity | int | matched units from one lot |
| buyTotal | long | gp cost of the matched units (exact split of the lot's `cost`) |
| sellTotal | long | gp received for the matched units (exact split of the sell `total`, gross) |
| tax | long | `quantity × GeTax.tax(itemId, sellTotal / quantity)` |
| profit | long | `sellTotal − tax − buyTotal` |
| buyTime / sellTime | Instant | |

`buyUnitPrice()` / `sellUnitPrice()` = total / quantity, derived for display only; never used in profit.

**Tax approximation**: `tax` is `GeTax` applied per unit to the average sell price of the matched units (`sellTotal / quantity`, floor), times `quantity`. The game taxes each fill at its own price, so when a sell filled at mixed prices the flip's tax may differ from the tax actually charged by a few gp. `buyTotal` and `sellTotal` are exact.

A sell of n consumes lots oldest first; each consumed lot portion yields one `Flip`; leftover sell units with no lot yield nothing and their share of the sell total is dropped (FR-033). Example: lots 50 for 50,000 then 50 for 52,500, sell 60 for 66,000 → flips (50, buyTotal 50,000, sellTotal 55,000) and (10, buyTotal 10,500, sellTotal 11,000). Exactness example: a lot of 3 units costing 1,000 gp consumed 1 then 2 → buyTotals 333 and 667.

### BuyLimitWindow (persisted)
`itemId int`, `start Instant`, `bought int`. Open while `now < start + 4h`; expired windows are pruned. See research R9.

### ProfitSummary (published view)
`session`, `today`, `allTime` (long gp) = Σ `Flip.profit` with `sellTime` ≥ session start / local midnight / always. Session start = the most recent login of this account (reset on each login, FR-034).

### AccountStore (spec: Account store; persisted, see contracts/account-store.md)
`schemaVersion`, `slots[8]`, `openLots`, `flips`, `limitWindows`, `favourites` (ordered set of item ids), `thresholds` (itemId → gp), `manualCapital` (Long?).

Published to UI and engine as an immutable `FlipTracker.View` (summary, active limit windows, bought-in-window map, favourites, thresholds, manual capital) through an `AtomicReference`.

**Account lifecycle** (all on the executor thread): on every login (`GameState.LOGGED_IN` after the login screen) set session start = now. On `AccountHashChanged`/login with a new hash `h` (≠ -1) → save current store, load `h`'s store, reset detected capital. On logout → save, reset detected capital, keep the view until the next login. On plugin stop (`shutDown`, on the EDT) → final save submitted to the executor, not awaited. On client exit (`ClientShutdown`; `shutDown` is not called) → final save submitted to the executor and its future passed to `ClientShutdown.waitFor`, which RuneLite's shutdown thread awaits.
