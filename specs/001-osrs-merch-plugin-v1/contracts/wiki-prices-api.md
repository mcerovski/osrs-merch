# Contract: OSRS Wiki real-time prices API (consumed)

The only external host. Owner: `com.osrsmerch.data.WikiPriceClient`. Shapes verified live on 2026-12-13 (see [research.md](../research.md) R2).

## Request rules (every call)

| Rule | Value |
|------|-------|
| Base URL | `https://prices.runescape.wiki/api/v1/osrs` (single constant) |
| Method | `GET`, no body |
| `User-Agent` | `osrs-merch RuneLite plugin (github.com/mcerovski/osrs-merch)` |
| Other headers | none added (no cookies, no auth) |
| Query params allowed | `timestamp` (`/1h`), `id` + `timestep` (`/timeseries`). Nothing else. |
| Player data | never: no name, account hash, capital, trades (FR-006, FR-061) |
| Thread | injected `ScheduledExecutorService`, synchronous `execute()` |
| HTTP client | injected `OkHttpClient.newBuilder()` with connect 3 s, read 5 s, call 5 s timeouts (`WikiPriceClient.httpClient`) |
| Response handling | non-2xx → `PriceApiException(status)`; body parsed by injected `Gson` from a stream; bodies never logged |

## Endpoints

| Call | Path | When | Parsed into |
|------|------|------|-------------|
| Catalogue | `/mapping` | startup if cache missing or ≥ 24 h old | `List<ItemMeta>` |
| Latest | `/latest` | every 60 s while active | `Map<Integer, PricePoint>` |
| Hourly | `/1h` | every 5 min while active | `HourlyVolumes` |
| Hourly backfill | `/1h?timestamp={bucketStart − k·3600}` for missing k ∈ 1..3 | after a `/1h` success that reveals missing buckets | `HourlyVolumes` |
| History | `/timeseries?id={itemId}&timestep=5m` and `...&timestep=24h` | detail view opened, if not cached < 5 min | `Timeseries` |

### `/mapping` response
```json
[{"examine":"...","id":10344,"members":true,"lowalch":20200,"limit":8,"value":50500,"highalch":30300,"icon":"3rd Age amulet.png","name":"3rd Age amulet"}]
```
Used: `id`, `name`, `limit` (may be absent), `members`. Others ignored.

### `/latest` response
```json
{"data":{"2":{"high":217,"highTime":1797163004,"low":213,"lowTime":1797163011}}}
```
Keys are item ids as strings. Any of the four fields may be `null`. Items never traded are absent.

### `/1h` response
```json
{"data":{"2":{"avgHighPrice":217,"highPriceVolume":551367,"avgLowPrice":211,"lowPriceVolume":751111}},"timestamp":1797156000}
```
`timestamp` = hour-aligned start of the bucket (last complete hour). `avgHighPrice`/`avgLowPrice` may be `null` and are parsed as `Double` (v2 returns decimals).

### `/timeseries` response
```json
{"data":[{"timestamp":1797053400,"avgHighPrice":219,"highPriceVolume":44471,"avgLowPrice":216,"lowPriceVolume":33202}],"itemId":2}
```
365 points, ascending. `5m` ≈ 30 h (trimmed to 24 h); `24h` ≈ 1 y.

## Failure behaviour

| Failure | Behaviour |
|---------|-----------|
| 403 | WARN log once ("User-Agent rejected"), backoff, keep last snapshot |
| 5xx, timeout, I/O error, malformed JSON | backoff, keep last snapshot, `MarketSnapshot.lastError` set (`offline` set when it was `/latest`) |
| Network failure (connect error or timeout, no HTTP status) | as above, and the remaining endpoints of that poll tick are skipped (they stay due for a later tick) |
| Backoff | per endpoint: 1, 2, 4, 8, 10, 10 ... min; reset on success |
| History failure | detail view shows "History unavailable"; no effect on the rest (FR-045) |

## Budget (FR-004, SC-006)

Steady state: 60 `/latest` + 12 `/1h` per hour = 1.2 requests/min. Cold start adds 1 `/mapping` + 3 `/1h` backfill; the first snapshot is published after `/latest` + current `/1h`, and the backfill follows on the next `poll()` call in the same tick. `/timeseries` only on explicit detail opens.

## Note: `/1h` staleness (recorded in T003)

Bare `/1h` can serve a stale bucket (~149 min old when recorded); `/1h?timestamp=<t>` is fresh. The repository therefore ALWAYS sends `timestamp = floor(now/3600)*3600 - 3600` (last complete hour). If the returned `data` map is empty, it retries once with `timestamp - 3600`. Backfill requests use the 3 hours before the bucket actually used. `/latest` freshness is still expected within 10 minutes.
