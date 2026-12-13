# OSRS Merch

A RuneLite plugin that ranks Grand Exchange flips by realistic profit, using live OSRS Wiki prices.

- Ranks the top 50 flip candidates for your free GE slots and capital.
- Tracks your flips (FIFO, tax-aware) and 4-hour buy-limit windows.
- Item detail view with price history, plus a watchlist.
- Information only. It never clicks, offers or automates anything in the GE.

## Install

Open RuneLite, go to the Plugin Hub, search for "OSRS Merch" and install it.

## Data source

Prices come from the [OSRS Wiki real-time prices API](https://prices.runescape.wiki/) at `prices.runescape.wiki`.

| Endpoint | When |
|---|---|
| `/mapping` | Once a day |
| `/latest` | Every 60 s |
| `/1h` | Every 5 min |
| `/timeseries` | Only when an item detail view opens (cached 5 min) |

- Steady state is about 1.2 requests per minute.
- Every request sends `User-Agent: osrs-merch RuneLite plugin (github.com/mcerovski/osrs-merch)`.
- Requests carry only item ids and query parameters. No player data is sent.

## Ranking

All numbers come from the Wiki `/latest` (instant buy/sell) and `/1h` (volume) data.

| Term | Definition |
|---|---|
| GE tax | 2% of the sell price, rounded down, capped at 5M per item. Zero below 50 gp and for tax-exempt items. |
| Profit/unit | `sell - tax - buy` |
| ROI | `profit/unit / buy` |
| 4h volume | `min(high volume, low volume)` summed over the last hourly windows |
| Expected fill | `floor(4h volume * fill share)`; fill share is a setting, default 10% |
| Recommended qty | `min(remaining buy limit, capital per slot / buy-at, expected fill)` |
| Confidence | `ageFactor * spreadFactor` (below) |
| Score | `qty * profit/unit * confidence` |

Confidence, both factors in (0, 1]:

- `ageFactor = 1 - 0.5 * min(age, maxStaleness) / maxStaleness`, where age is the older of the two price timestamps. 1.0 when fresh, 0.5 at the max staleness setting (default 30 min). Older items are excluded.
- `spreadFactor = min(1, 2 * avgSpread4h / spread)`, where `avgSpread4h` is the volume-weighted average high minus average low over the hourly windows, and `spread` is the current high minus low. No penalty up to 2x the usual spread, 0.5 at 4x. 1.0 when there is no usable history.

Equal scores are ordered randomly, so the same item does not always sit on top. You can also sort by ROI, profit/unit or volume.

## Local storage

- Everything lives in `~/.runelite/osrs-merch/`: one folder per account, plus a shared price cache.
- Flips, buy-limit windows, watchlist and manual capital are stored there.
- None of it is uploaded, and nothing is written to RuneLite's synced config.

## Screenshots

![Opportunities](docs/screenshots/opportunities.png)
![Flips](docs/screenshots/flips.png)
![Item detail](docs/screenshots/detail.png)

## Development

`scripts/dev.sh <command>` wraps the local workflow. It expects a RuneLite clone at `../runelite` (override with `RUNELITE_DIR`) and JDK 22 (override with `DEV_JAVA_HOME`).

| Command | Does |
|---|---|
| `sync` | Publish the RuneLite clone to mavenLocal and build its client jar |
| `build` | Compile and test the plugin |
| `deploy` | Build the plugin jar into `~/.runelite/sideloaded-plugins` |
| `client` | Launch the RuneLite clone in developer mode |
| `start` | `deploy` then `client` |
| `run` | Dev client with the plugin loaded as builtin (fastest loop) |
| `creds` | Refresh Jagex login tokens from a running Jagex-Launcher client |

## Licence

BSD 2-Clause. See [LICENSE](LICENSE).
