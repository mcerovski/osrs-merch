# Contract: Local files

All files live under `RUNELITE_DIR/osrs-merch/` (`~/.runelite/osrs-merch/` by default). Nothing here is ever sent anywhere (FR-061). Writes are atomic: write `<name>.tmp`, then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`, always on the executor. A file that fails to parse is renamed `<name>.corrupt-<epochSeconds>` and treated as missing (WARN log, no crash). WARN and other logs never include an account-hash directory path or the hash itself.

## Per-account store: `<accountHash>/account.json`

Owner: `com.osrsmerch.flips.FlipStore`. `<accountHash>` is `client.getAccountHash()` as a decimal string; `-1` (unknown) never gets a directory. Saved debounced (≤ 1 write / 5 s), and on logout, account switch and plugin shutdown (the plugin-stop save is submitted to the executor from `shutDown` without waiting; on client exit the save's future is passed to `ClientShutdown.waitFor` and awaited by RuneLite's shutdown thread).

```json
{
  "schemaVersion": 1,
  "manualCapital": 10000000,
  "slots": [
    {"itemId": 2, "side": "BUY", "state": "BUYING", "price": 210, "totalQuantity": 10000, "filled": 4000, "spent": 840000},
    null, null, null, null, null, null, null
  ],
  "openLots": [
    {"itemId": 2, "remaining": 4000, "cost": 840000, "time": 1797160000}
  ],
  "flips": [
    {"itemId": 2, "quantity": 100, "buyTotal": 100000, "sellTotal": 110000, "tax": 2200, "profit": 7800, "buyTime": 1797150000, "sellTime": 1797155000}
  ],
  "limitWindows": [
    {"itemId": 2, "start": 1797160000, "bought": 4000}
  ],
  "favourites": [2, 13190],
  "thresholds": {"13190": 5000}
}
```

| Field | Rules |
|-------|-------|
| `schemaVersion` | 1. Unknown higher version → treat as corrupt (rename, start empty). |
| `manualCapital` | null/absent = use detected capital (FR-021a) |
| `slots` | exactly 8 entries; `null` = empty/unknown |
| `openLots` | FIFO order per item = array order filtered by `itemId`; `cost` = gp paid for the `remaining` units (exact split, data-model "Exact split") |
| `flips` | append-only, ascending `sellTime`; `profit = sellTotal − tax − buyTotal`; unit prices are not stored (display = total / quantity) |
| `limitWindows` | expired entries (`start + 4h ≤ now`) pruned on load and save |
| `favourites` | ordered, unique ids |
| `thresholds` | gp per unit after tax, > 0; key must be a favourite |
| times | epoch seconds |

## Public price cache: `cache/`

Owner: `com.osrsmerch.data.PriceRepository`. Holds only public Wiki data.

| File | Content | Used when |
|------|---------|-----------|
| `cache/mapping.json` | `{"fetchedAt": <epoch s>, "items": [<mapping entries>]}` | Reused if `fetchedAt` < 24 h old (FR-001) |
| `cache/latest.json` | `{"fetchedAt": <epoch s>, "data": {<latest map>}}` | Start-up and offline (FR-008, FR-050) |
| `cache/hourly.json` | `{"buckets": [{"timestamp": <s>, "data": {<1h map>}}]}` (≤ 4) | Start-up and offline, so volume and fill are known without connectivity |

Loaded data is marked `fromCache` and shows its original age; it is never presented as fresh (FR-025).
