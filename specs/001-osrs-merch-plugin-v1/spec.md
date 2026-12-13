# Feature Specification: OSRS Merch Plugin v1

**Feature Branch**: `001-osrs-merch-plugin-v1`

**Created**: 2026-12-13

**Status**: Draft

**Input**: User description: "OSRS Merch plugin v1. Implement the OSRS Merch RuneLite plugin as specified in `PRD.html` (problem, goals/non-goals, domain rules §4, FR-1..FR-13, non-functional requirements §6, data sources §7) and `PLAN.html` (architecture, design decisions, ranking algorithm §4, refresh schedule §5, phases §6, testing strategy §7). Phase 0 (scaffold) is done. Deliver in order: 1. Data layer, 2. Engine, 3. Panel MVP, 4. Flip tracking and buy limits, 5. History and watchlist, 6. Hardening (the Plugin Hub PR itself is out of scope)."

**Source of truth**: `PRD.html` and `PLAN.html` in the repository root. Where this spec and those documents differ, the PRD domain rules (§4) win for every number shown to the player.

## Clarifications

### Session 2026-12-13

- Q: Where should the player's capital come from: manual entry only, or also auto-read from coins and platinum tokens in the inventory and bank? (FR-021) → A: Both. Manual entry, plus auto-read of coins and platinum tokens from the inventory and bank whenever the client has seen them, using local game state only.
- Q: Should the expected fill share be fixed at 10% of 4-hour volume, or a player setting? (FR-013) → A: A plugin setting, defaulting to 10%.
- Q: How should capital be allocated across GE slots: an even split, or also a per-item cap to force diversification? (FR-015) → A: Even split, capital per slot = capital ÷ free slots, with the list ranked greedily by score. No per-item cap in v1; knapsack-style or diversified allocation is post-v1.
- Q: Should the Plugin Hub listing keep the name "OSRS Merch" or get a more distinctive name before release? (FR-063) → A: Keep "OSRS Merch".

## User Scenarios & Testing *(mandatory)*

### User Story 1 - See what to flip and how many, sized to my cash (Priority: P1)

A player opens the OSRS Merch side panel in the RuneLite client, enters (or has detected) how much cash they have and how many Grand Exchange slots are free, and gets a ranked list of items to flip. Each row shows the buy-at and sell-at prices, profit per unit after GE tax, ROI, a recommended quantity, the potential profit for that quantity, recent traded volume and how old the prices are. The player can filter and re-sort the list. No account, login or setup is needed: it works on install.

**Why this priority**: This is the product. Discovery of capital-aware, after-tax, fill-adjusted opportunities is the core value and the main differentiator from existing tools. Everything else builds on the same price data and rules.

**Independent Test**: Install the plugin in a clean client, log in, open the panel, enter 10M capital and 8 slots. A ranked list appears within 3 seconds; for 3 sampled items, buy-at, sell-at, tax, profit/unit, ROI, recommended quantity and potential profit match a hand calculation using the PRD §4 rules.

**Acceptance Scenarios**:

1. **Given** price data is available and capital is 10,000,000 gp with 8 free slots, **When** the player opens the panel, **Then** the list is ranked by score (fill-adjusted potential profit) descending and every row shows item, buy at, sell at, profit/unit, ROI, recommended qty, potential profit, volume and age.
2. **Given** an item with instant-buy 1,000,000 gp and instant-sell 950,000 gp, **When** it is ranked, **Then** tax is 20,000 gp, profit/unit is 30,000 gp and ROI is about 3.16%.
3. **Given** an item whose buy limit is lower than both what capital allows and the expected fill, **When** it is ranked, **Then** the recommended quantity equals the buy limit (and likewise for each of the other two limits when it is the smallest).
4. **Given** an item whose profit after tax is zero or negative, or whose prices are older than the maximum staleness while prices are live, **When** the list is built, **Then** that item does not appear (cached or offline data is shown flagged instead, FR-012, FR-050).
5. **Given** the list is shown, **When** the player sets a min ROI of 2% and hides members items, **Then** only F2P items with ROI of at least 2% remain, and **When** they sort by volume, **Then** rows reorder by volume descending.
6. **Given** the panel is open, **When** 60 seconds pass, **Then** prices refresh in the background without freezing or stuttering the game client, and the data-age footer updates.
7. **Given** the player has not entered a capital value and holds 2,000,000 coins and 3 platinum tokens in the inventory and 5,000,000 coins in the bank (seen this session), **When** the panel ranks, **Then** capital is 7,003,000 gp and is shown as detected; **When** the player then types 1,000,000, **Then** the manual value is used until they clear it.

---

### User Story 2 - Track my own flips and realized profit (Priority: P2)

While the player trades on the Grand Exchange, the plugin observes their own offers, pairs completed buys with later sells of the same item (oldest buys first), applies GE tax to the sells, and shows realized profit for this session, today and all time. History survives client restarts and is kept separately for each RuneScape account on the machine.

**Why this priority**: Grinder flippers need profit tracking to judge whether suggestions work, and it is the data needed to verify the accuracy success metric. It depends on nothing in Story 1 except the tax rule.

**Independent Test**: Buy and then sell a cheap item on a real account; the panel shows one flip with realized profit equal to sell total minus tax minus buy total. Feed synthetic offer sequences (partial fills, cancels, login replays) and confirm the exact expected profit with no double counting.

**Acceptance Scenarios**:

1. **Given** the player buys 100 of an item at 1,000 gp and later sells 100 at 1,100 gp, **When** both offers complete, **Then** one flip is recorded with realized profit 100 × (1,100 − 22 − 1,000) = 7,800 gp.
2. **Given** a buy offer that fills 40 of 100 and is then cancelled, **When** the cancel is observed, **Then** 40 units are recorded as bought and nothing more.
3. **Given** offers already in progress when the player logs in, **When** the client replays the existing offer states on login, **Then** no fill is counted twice.
4. **Given** two buy lots (50 at 1,000 gp, then 50 at 1,050 gp) and a sell of 60, **When** the sell completes, **Then** the sell is matched to the first 50 and then 10 of the second lot (oldest first).
5. **Given** the player has two accounts, **When** they log in on each, **Then** each account sees only its own flip history and totals.

---

### User Story 3 - Respect my buy limits (Priority: P2)

For each item the player has bought, the panel shows how many units they have bought in the current 4-hour buy-limit window and how long until it resets, and the recommended quantity in the opportunity list is reduced by what they have already bought.

**Why this priority**: Recommending more than the player can buy is the most common way a raw margin list misleads. It reuses the buy events captured by Story 2.

**Independent Test**: Buy 300 units of an item with a 500 buy limit; the item's recommended quantity drops to at most 200 and a timer shows the time remaining from the first buy in that window. After the window expires, the full limit is available again.

**Acceptance Scenarios**:

1. **Given** an item with a buy limit of 500 and 300 already bought in the current window, **When** the list is ranked, **Then** that item's recommended quantity is at most 200.
2. **Given** the first buy in the window happened 3h10m ago, **When** the player views the item's limit status, **Then** it shows about 50 minutes until reset.
3. **Given** the window has fully elapsed, **When** the list is ranked, **Then** the full buy limit is available again.
4. **Given** the client is restarted mid-window, **When** the player logs back in, **Then** the bought count and reset time are unchanged.

---

### User Story 4 - Check an item's price and volume history before committing (Priority: P3)

The player opens an item from the list and sees small price and volume charts for the last 24 hours (5-minute steps) and the last year (daily steps), so they can judge whether a margin is normal or a spike.

**Why this priority**: High-value merchers need to check volatility before tying up capital, but the ranked list is useful without it.

**Independent Test**: Open the detail view for an item; both charts render in under 1 second. Close and reopen within 5 minutes; no new data request is made.

**Acceptance Scenarios**:

1. **Given** an item in the list, **When** the player opens its detail view, **Then** a 24-hour and a 1-year price and volume chart are shown.
2. **Given** the detail view was opened less than 5 minutes ago, **When** the player opens it again, **Then** the charts appear from the local copy without contacting the price source.
3. **Given** the history request fails, **When** the detail view opens, **Then** a clear "history unavailable" message is shown and the rest of the panel keeps working.

---

### User Story 5 - Watchlist and margin alerts (Priority: P3)

The player marks items as favourites. Favourites are pinned at the top of the panel. Optionally, the player sets a margin threshold for a favourite and gets a client notification when its margin crosses that threshold.

**Why this priority**: Convenience for repeat merchers; depends on the core list.

**Independent Test**: Favourite two items; they stay at the top under any sort or filter. Set a threshold just below an item's current margin; one notification fires when it crosses and no repeat fires until it drops back below and crosses again.

**Acceptance Scenarios**:

1. **Given** two favourited items, **When** the player sorts or filters the list, **Then** both remain pinned at the top.
2. **Given** a favourite with a margin threshold of 5,000 gp and a current margin of 4,800 gp, **When** a refresh shows 5,200 gp, **Then** exactly one notification is sent.
3. **Given** a notification was sent and the margin stays above the threshold, **When** later refreshes happen, **Then** no further notification is sent until the margin falls below and crosses again.
4. **Given** favourites exist, **When** the client restarts, **Then** the favourites and thresholds are still there.

---

### User Story 6 - Keep working when the price source is down, and be ready for the Plugin Hub (Priority: P3)

If the price source is unreachable or returns errors, the plugin keeps showing the last cached data with a clear data-age warning, retries politely, and recovers on its own. The plugin ships with a README that discloses the third-party data source and explains the formula, and it meets Plugin Hub submission requirements.

**Why this priority**: Required for a trustworthy release and Hub approval, but it hardens the earlier stories rather than adding new value of its own.

**Independent Test**: Block network access to the price source after one successful session; restart the client. The panel shows the cached opportunities with a visible warning and data age within 3 seconds. Unblock it; fresh data appears without user action.

**Acceptance Scenarios**:

1. **Given** a previous successful session left cached data, **When** the client starts with the price source unreachable, **Then** the panel shows the cached list with a warning and its age (including items older than the maximum staleness, each flagged stale/offline), and never labels it as fresh.
2. **Given** repeated failures, **When** the plugin retries, **Then** the wait between retries grows (1, 2, 4 ... minutes) up to a 10-minute maximum.
3. **Given** the first ever start with no cache and no connectivity, **When** the panel opens, **Then** it shows an empty state explaining that price data could not be loaded.
4. **Given** the release candidate, **When** a reviewer checks it, **Then** the README discloses the OSRS Wiki prices API as the data source, explains the ranking formula, and the plugin meets the Hub requirements in FR-062.

---

### Delivery Phases

The task's phase order (PLAN.html §6) is preserved. Planning and task generation MUST keep this order. Phase 0 (scaffold) is done.

| Phase | Name | Delivers | Stories / FRs |
|-------|------|----------|---------------|
| 1 | Data layer | Item catalogue, latest prices, hourly volumes, item history retrieval; local cache; recorded real responses used as test fixtures | Foundation for US1, US4, US6; FR-001 to FR-008 |
| 2 | Engine | GE tax and opportunity ranking, written test-first | US1; FR-010 to FR-018 |
| 3 | Panel MVP | Side panel with capital/slot inputs (manual or detected capital), filters, sortable table, settings, data-age footer | US1 (MVP complete); FR-020 to FR-027 |
| 4 | Flip tracking and buy limits | Observe own GE offers, oldest-first buy/sell pairing, 4-hour limit windows, per-account local store | US2, US3; FR-030 to FR-038 |
| 5 | History and watchlist | Item detail charts from history data, favourites, margin notifications | US4, US5; FR-040 to FR-045 |
| 6 | Hardening | Offline mode, README with data-source disclosure, Plugin Hub readiness (the Hub PR is out of scope) | US6; FR-050 to FR-052, FR-062 |

### Edge Cases

- An item has only one side priced (no instant-buy or no instant-sell price): it is excluded from ranking.
- An item has no buy limit in the catalogue: its quantity is limited only by capital and expected fill.
- Sell price under 50 gp: tax is 0. Sell price high enough that 2% exceeds 5,000,000 gp (above 250M): tax is capped at 5,000,000 gp per unit.
- Tax-exempt items (for example Old school bond): tax is 0.
- Capital is 0, or smaller than the cheapest buy-at price: the list is empty with a message saying capital is too low.
- Free slots is 0: no recommendations are made and the panel says all slots are in use.
- Not logged in and no manual capital entered: no recommendations are made and the panel asks the player to enter capital or log in.
- Prices come from the local cache, or the latest refresh failed (offline): rows older than the maximum staleness are still shown, flagged stale/offline, never excluded and never presented as fresh.
- A favourite has no current price on one side: it stays pinned, shown as a "no price" row.
- Bank not yet seen this session: detected capital counts the inventory only and the panel says the bank total is not known yet.
- The player switches accounts: detected capital is reset and re-read for the new account.
- Traded volume on either side over the last 4 hours is 0, so expected fill is 0: the item is excluded.
- Recommended quantity works out to 0 for any reason (limit used up, capital, fill): the item is excluded from the ranked list (favourites still show, per FR-043).
- A margin far wider than the recent hourly average spread (a likely one-off or manipulated trade): its confidence, and therefore its rank, is reduced.
- The price source rejects the request (403), errors (5xx) or times out: retry with growing back-off, keep showing cached data with its age.
- First run with no cache and no connectivity: empty state with an explanation, no crash.
- Price timestamps slightly ahead of the local clock: age is shown as 0, never negative.
- A new item appears in live prices but not yet in the cached catalogue: it is ignored until the catalogue is next refreshed.
- Login replays existing offer states: they are not counted as new fills.
- A buy offer partially fills and is then cancelled: only the filled units count, toward both flips and the buy limit.
- A sell has no earlier tracked buy (items owned before install, or from drops): it is not paired into a flip and adds no realized profit.
- The player switches accounts mid-session: tracking switches to that account's history and limits.
- The client restarts mid buy-limit window: the window and bought count are restored.

## Requirements *(mandatory)*

### Functional Requirements

**Price data (Phase 1)**

- **FR-001**: The plugin MUST load the item catalogue (name, buy limit, members flag) on startup and reuse a local copy when it is less than 24 hours old.
- **FR-002**: The plugin MUST refresh the latest instant-buy and instant-sell prices, with their timestamps, for all items every 60 seconds while the data is needed.
- **FR-003**: The plugin MUST refresh hourly average prices and traded volumes for all items every 5 minutes, and on startup MUST backfill the previous 4 hours so 4-hour volume is available at once.
- **FR-004**: Live price and volume data MUST be fetched only in bulk (all items per request), never by polling individual items. Steady-state traffic MUST stay at or below about 2 requests per minute.
- **FR-005**: Polling MUST run only while price data is needed: the player is logged in, automatic refresh is on (FR-024), and either the panel is visible or margin alerts are enabled with at least one threshold set (FR-044). Otherwise polling MUST pause. Flip tracking is driven by trade events and does not keep polling running.
- **FR-006**: Every request MUST identify the plugin by name (the price source rejects generic clients), and MUST carry no player-identifying information: only item ids and query parameters.
- **FR-007**: After a failed request the plugin MUST wait before retrying, doubling the wait each time (1, 2, 4 ... minutes) up to 10 minutes, and reset the wait after a success.
- **FR-008**: The plugin MUST keep a local copy of the catalogue and the last latest-prices snapshot so it can start and show data without connectivity.

**Ranking rules (Phase 2; PRD §4)**

- **FR-010**: GE tax per unit MUST be 2% of the sell price, rounded down, capped at 5,000,000 gp per unit; 0 when the sell price is under 50 gp; 0 for tax-exempt items. The exempt list MUST be verified against the OSRS Wiki at implementation time and kept in one place.
- **FR-011**: Profit per unit MUST be instant-buy price − tax(instant-buy price) − instant-sell price. ROI MUST be profit per unit ÷ instant-sell price.
- **FR-012**: Items MUST be excluded when either price is missing, profit per unit is 0 or less, or, while prices are live, the older of the two price timestamps is older than the maximum staleness setting. When prices come from the local cache or the latest refresh failed (offline), the staleness exclusion MUST NOT apply; those rows MUST be shown flagged as stale/offline (FR-026, FR-050).
- **FR-013**: 4-hour volume MUST be the smaller of the instant-buy and instant-sell traded volumes over the last 4 hourly windows. Expected fill MUST be floor(4-hour volume × fill share), where fill share is a player setting (FR-024) defaulting to 10%.
- **FR-014**: Recommended quantity MUST be the smallest of: remaining buy limit (buy limit minus units already bought in the current window; unlimited if the item has none), floor(capital per slot ÷ instant-sell price), and expected fill.
- **FR-015**: Capital per slot MUST be capital ÷ free slots (an even split). Each item MUST be sized independently against that capital per slot and the list ranked greedily by score (FR-016). v1 MUST NOT apply a per-item capital cap or cross-slot (knapsack-style) allocation.
- **FR-016**: Potential profit MUST be recommended quantity × profit per unit. Ranking score MUST be potential profit × a confidence factor between 0 (exclusive) and 1 that lowers the score for stale prices and for margins much wider than the item's recent hourly average spread.
- **FR-017**: Items whose recommended quantity is 0 MUST be excluded from the ranked list.
- **FR-018**: Items with equal score MUST be ordered randomly per refresh, so all players do not see an identical order (PRD §10 mitigation).

**Panel (Phase 3)**

- **FR-020**: The plugin MUST provide a side panel listing the top-ranked opportunities with columns: item, buy at, sell at, profit/unit, ROI, recommended qty, potential profit, volume, age.
- **FR-021**: The player MUST be able to enter their capital and number of free GE slots (0 to 8), and changes MUST re-rank the list immediately.
- **FR-021a**: The plugin MUST also detect capital from local game state: coins plus 1,000 gp per platinum token, summed over the inventory and the bank contents last seen this session. When a detected amount is known and the player has not entered a manual value, it MUST be used as capital; a manual value MUST take precedence until the player clears it. The panel MUST show which source is in use, and detected capital MUST NOT leave the player's machine (FR-061). When there is no manual value and nothing has been detected (for example before login), the panel MUST make no recommendations and ask the player to enter capital or log in.
- **FR-022**: The player MUST be able to filter by min/max price, min volume, min ROI, members/F2P, max staleness, and hide items by name. A minimum-volume filter MUST be on by default.
- **FR-023**: The player MUST be able to sort by score/potential profit (default), ROI, profit/unit and volume.
- **FR-024**: Settings MUST include: automatic refresh on/off, fill share (default 10%, FR-013), default filters and maximum staleness. Settings persist across restarts.
- **FR-025**: The panel MUST show a footer with the age of the current price data, and a clear error/offline state when the latest refresh failed. Stale data MUST never be presented as fresh.
- **FR-026**: Rows whose prices are older than a warning age (but within max staleness) MUST be visibly flagged.
- **FR-027**: Ranking and refreshing MUST never freeze or stutter the game client.

**Flip tracking and buy limits (Phase 4)**

- **FR-030**: The plugin MUST observe the player's own Grand Exchange offer updates and derive incremental filled quantities and prices by comparing each update with the slot's previous state.
- **FR-031**: Offer states replayed by the client on login MUST NOT be counted as new fills.
- **FR-032**: Cancelled offers MUST count only the units filled before cancellation.
- **FR-033**: The plugin MUST pair buys and sells of the same item into flips, oldest buys first, applying GE tax (FR-010) to sell proceeds. Realized profit MUST be computed from gp totals (sell total − tax − buy total), so buy cost and sell proceeds match the coins actually paid and received. Tax MUST be computed per unit on the average sell price of the matched units and multiplied by the quantity; on sells filled at mixed prices it may differ by a few gp from the tax the game charged. Unit prices are for display only. Sells with no earlier tracked buy MUST NOT create a flip.
- **FR-034**: The plugin MUST show realized profit (after tax) for the current session, today and all time. The session is the time since the current login and resets on each login.
- **FR-035**: For each item, the plugin MUST track a 4-hour buy-limit window starting at the first buy in that window, and show units bought in the window and time until reset.
- **FR-036**: Units already bought in the current window MUST reduce the recommended quantity (FR-014).
- **FR-037**: Flip history, buy-limit windows and favourites MUST be stored locally on the player's machine, separately per RuneScape account, and survive restarts.
- **FR-038**: Switching accounts MUST switch the tracked history and limits to that account.

**History and watchlist (Phase 5)**

- **FR-040**: The player MUST be able to open an item detail view with price and volume charts for the last 24 hours (5-minute steps) and the last year (daily steps).
- **FR-041**: History MUST be fetched only when the detail view is opened, and reused for 5 minutes without a new request.
- **FR-042**: The player MUST be able to mark and unmark items as favourites.
- **FR-043**: Favourites MUST be pinned at the top of the panel regardless of sort and filters, showing their current numbers. A favourite with no current price on one side MUST still be pinned, shown as a "no price" row.
- **FR-044**: The player MAY set a margin threshold per favourite; the plugin MUST send one client notification when the margin rises across the threshold and MUST NOT repeat it until the margin has fallen below and risen across again. Alerts MUST NOT be evaluated from prices older than the maximum staleness or from cached/offline data. Notifications are off by default.
- **FR-045**: A failed history fetch MUST show a clear message in the detail view without affecting the rest of the panel.

**Hardening and release readiness (Phase 6)**

- **FR-050**: With the price source unreachable, the plugin MUST keep working on cached data with a visible warning and data age, showing cached rows flagged stale/offline even when they are older than the maximum staleness (FR-012), and recover without user action when the source returns.
- **FR-051**: The repository MUST include a README that discloses the OSRS Wiki prices API as the third-party data source, explains the ranking formula, and includes screenshots.
- **FR-052**: The plugin's memory use MUST stay under 30 MB (PRD §6; measured by SC-005).

**Cross-cutting constraints**

- **FR-060**: The plugin MUST be information-only: it MUST NOT place, modify or pre-fill GE offers, automate input, or change menu entries to place offers. It MUST NOT include features that coordinate trading across players.
- **FR-061**: No information about the player (name, account identifier, capital, trades) MUST leave their machine.
- **FR-062**: The plugin MUST meet the RuneLite Plugin Hub submission rules (required Java version, no runtime dependencies beyond what the client provides, no reflection or native code, a licence file, disclosure of external requests). Submitting the Hub PR is out of scope.
- **FR-063**: The plugin MUST be listed under the display name "OSRS Merch" in the client and on the Hub.

### Out of Scope (v1)

- Automating or pre-filling GE offers (never allowed).
- A backend of our own, accounts, or uploading player trades.
- Price prediction or ML forecasting.
- Group or multi-player coordination features.
- RS3.
- Live margin overlay on the GE offer screen (PRD FR-11) and CSV export of flips (PRD FR-13): deferred to post-v1 per PLAN §8.
- Multi-year history beyond 1 year, margin trend arrows, knapsack-style slot allocation: post-v1 per PLAN §8.
- Opening the Plugin Hub submission PR.

### Key Entities *(include if feature involves data)*

- **Item**: a tradeable item from the catalogue. Id, name, buy limit (may be absent), members flag.
- **Latest price**: an item's instant-buy and instant-sell prices, each with the time of the last trade. Either side may be missing.
- **Volume window**: per item, average prices and traded volumes on each side for one hour. Four consecutive windows make up the 4-hour volume.
- **Market snapshot**: one consistent, read-only view of the catalogue, latest prices and recent volume windows, replaced as a whole on each refresh.
- **Ranking settings**: capital (with its source: manual or detected), free slots, fill share, filters, max staleness, sort order.
- **Opportunity**: one ranked row. Item, buy at, sell at, tax, profit/unit, ROI, recommended qty, potential profit, 4-hour volume, data age, confidence, score.
- **Trade**: an incremental fill of the player's own offer. Item, side (buy/sell), quantity, unit price, time.
- **Flip**: a matched buy lot and sell lot for one item. Quantity, buy cost, sell proceeds, tax, realized profit, times.
- **Buy-limit window**: per account and item, the window start (first buy) and units bought; resets 4 hours after start.
- **Account store**: everything kept for one RuneScape account on the local machine: trades, flips, open lots, buy-limit windows, favourites and thresholds.
- **Item history**: per item, price and volume points at 5-minute steps (24h) or daily steps (1y), fetched on demand.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: After login, the panel shows its first useful ranked suggestion within 3 seconds.
- **SC-002**: For liquid items (more than 1,000 traded per hour), shown profit/unit is within ±10% of realized profit per unit on tracked flips.
- **SC-003**: For 3 hand-checked items, every number in the row exactly matches a manual calculation using the PRD §4 rules.
- **SC-004**: Re-ranking the full catalogue (about 4,700 items) after a refresh takes under 50 ms, and players see no client stutter during refreshes.
- **SC-005**: The plugin's memory use stays under 30 MB.
- **SC-006**: Averaged over an hour of steady use, the plugin makes no more than about 2 requests per minute to the price source, and makes no per-item requests except on explicit detail-view opens.
- **SC-007**: Opening an item's detail view shows its charts in under 1 second; reopening it within 5 minutes makes no new request.
- **SC-008**: With the price source unreachable, 100% of starts that have a cache show cached opportunities (including those older than the maximum staleness, flagged stale/offline) with a visible warning and data age within 3 seconds.
- **SC-009**: For synthetic offer sequences covering partial fills, cancels and login replays, realized profit and buy-limit counts match the expected values exactly, with zero double-counted fills.
- **SC-010**: No outbound request contains player-identifying information (verified by inspecting every request type).
- **SC-011**: The release candidate meets every Plugin Hub submission requirement in FR-062, so the eventual submission can be approved on the first or second attempt.

## Assumptions

- Prices, volumes, the catalogue and item history come only from the OSRS Wiki real-time prices API (verified live 2026-12-13: ~4,682 catalogue items). The official Jagex API and Weird Gloop are not used in v1.
- Instant-buy price ("high") is the flipper's sell target and instant-sell price ("low") is the buy target, per PRD §4.
- The fill share setting accepts 1% to 100%; values outside that range are rejected (default 10%, FR-013).
- A "session" is the time since the current login; it resets on each login. Detected bank capital is held only for the current session (until logout or account switch); after a restart it counts again once the bank is opened. Session profit (FR-034) starts at the login.
- Manual capital is stored per account. Before login, a typed value is used for this client run only and is not saved to any account; after login the account's stored value (or detected capital) applies.
- The panel shows the top 50 ranked rows by default. PLAN §4 says "top N" without a number.
- The default maximum staleness is 30 minutes and the row warning age is 10 minutes. Both are player settings (FR-024); the PRD gives no values.
- The default minimum-volume filter is 1,000 units of 4-hour volume (PRD §10 asks for it to be on by default but gives no value). It can be changed in settings.
- The confidence factor's exact shape is a planning decision, as long as it stays in (0, 1], is transparent, and is unit-tested.
- "Today" for profit totals uses the player's local calendar day.
- The buy-limit window follows the PRD/PLAN model: 4 hours from the first buy in the window.
- The plugin runs inside the RuneLite client and needs no setup, account or server.
- The free-slot input ranges from 0 to 8 (members have 8 GE slots; F2P players have fewer). 0 means all slots are busy and no recommendations are made.

## Dependencies

- OSRS Wiki real-time prices API (catalogue, latest, 1-hour and history endpoints) and its terms of use (descriptive identification required).
- The RuneLite client, its Grand Exchange offer events, and Plugin Hub submission rules.
- Jagex third-party client rules (information-only).
