# Contract: Plugin settings (`MerchConfig`)

`@ConfigGroup("osrsmerch")`. These are the user-facing settings (FR-022, FR-024, FR-044). They hold no player-identifying data, so `ConfigManager` is acceptable even though RuneLite may sync it. Capital is **not** stored here (see [account-store.md](./account-store.md)).

The panel's filter bar reads and writes the same keys, so the current filters are the persisted defaults (one source of truth). A `ConfigChanged` event for this group triggers a re-rank on the executor.

| Key | Type | Default | Constraint | Section | FR |
|-----|------|---------|-----------|---------|----|
| `autoRefresh` | boolean | true | | Refresh | FR-024 |
| `fillSharePercent` | int | 10 | `@Range(min=1,max=100)`, `@Units(PERCENT)` | Ranking | FR-013, FR-024 |
| `maxStalenessMinutes` | int | 30 | `@Range(min=1,max=1440)` | Ranking | FR-012, FR-024 |
| `warnAgeMinutes` | int | 10 | `@Range(min=1,max=1440)`; clamped below max staleness at use | Ranking | FR-026 |
| `freeSlots` | int | 8 | `@Range(min=0,max=8)`; hidden, edited in panel | hidden | FR-021 |
| `minPrice` | int | 0 | ≥ 0; 0 = off | Filters | FR-022 |
| `maxPrice` | int | 0 | ≥ 0; 0 = off | Filters | FR-022 |
| `minVolume` | int | 1000 | ≥ 0 (on by default) | Filters | FR-022 |
| `minRoiPercent` | double | 0.0 | ≥ 0 | Filters | FR-022 |
| `membership` | enum `ALL`/`MEMBERS`/`F2P` | `ALL` | | Filters | FR-022 |
| `hiddenItems` | String | "" | comma-separated item names, case-insensitive | Filters | FR-022 |
| `sort` | enum `SCORE`/`ROI`/`PROFIT_PER_UNIT`/`VOLUME` | `SCORE` | hidden, edited in panel | hidden | FR-023 |
| `marginAlert` | `Notification` | `Notification.OFF` | | Watchlist | FR-044 |

Price filters use `int` because RuneLite config spinners are int-based; `maxPrice` above 2,147,483,647 gp is not needed for filtering (0 = no upper bound).
