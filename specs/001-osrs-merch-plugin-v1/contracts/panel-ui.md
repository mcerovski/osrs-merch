# Contract: Side panel UI

Owner: `com.osrsmerch.ui`. Root `MerchPanel extends PluginPanel` (225 px wide), registered via `ClientToolbar` as a `NavigationButton` named "OSRS Merch". Uses RuneLite `ColorScheme`, `ItemManager.getImage` and `MaterialTabGroup`. Information only: no component writes to GE widgets, injects input or changes menu entries (FR-060).

## Layout (top to bottom)

1. **Inputs**: Capital field (accepts `10m`, `250k`, `1,000,000`; empty = detected) with a source label `manual` / `detected` / `detected (bank not seen yet)` / `none`. Free slots spinner 0..8. Refresh button.
2. **Tabs**: `Opportunities` | `Flips`.
3. **Opportunities tab**
   - `FilterBar` (collapsible): min/max price, min volume, min ROI %, membership, max staleness, hidden items. Edits write `MerchConfig` keys ([config.md](./config.md)).
   - Sort combo: Score (default), ROI, Profit/unit, Volume.
   - `OpportunityTable`: favourites first (star, pinned under any sort/filter, FR-043), then top 50 ranked rows. Row lines:
     - icon, name, favourite toggle
     - `Buy <low> → Sell <high>`
     - `<profit/unit> gp · <ROI>% · qty <recommended>`
     - `Potential <potential> · Vol <volume4h> · <age>`
   - Tooltip shows every field incl. tax and remaining buy limit. Rows with age > warn age are tinted and marked "stale" (FR-026).
   - Click a row → `ItemDetailPanel` replaces the list (back button returns).
4. **Flips tab** (`FlipsPanel`): realized profit Session / Today / All time (FR-034); active buy-limit windows: item, `bought / limit`, `resets in hh:mm` (FR-035).
5. **Footer**: `Prices: <age> ago` and status: `live`, `cached - offline` (warning colour), `error: <short reason>`, or `loading`.

## Empty and error states

| Condition | Message in list area |
|-----------|---------------------|
| No snapshot and no cache | "Price data could not be loaded. Retrying..." |
| freeSlots = 0 | "All GE slots are in use." |
| capital 0 or below every buy-at | "Capital too low for any suggestion." |
| Filters remove everything | "No items match the filters." |
| Not logged in | rows still shown from data; capital source shows `none` unless manual |

## Item detail view (FR-040, FR-041, FR-045)

Header: icon, name, current buy/sell, profit/unit, favourite toggle, margin threshold field (gp, empty = none). Four Java2D sparklines: 24 h price (avg high and avg low lines), 24 h volume (bars), 1 y price, 1 y volume. While loading: "Loading history..."; on failure: "History unavailable" (rest of panel unaffected).

## Threading

EDT only renders and forwards input. Re-rank, refresh, favourite toggles and threshold edits are submitted to the executor; results return via `SwingUtilities.invokeLater`.
