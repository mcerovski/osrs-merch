<!--
Sync Impact Report
- Version change: (template, unratified) -> 1.0.0
- Modified principles: n/a (initial ratification); placeholders replaced by:
  I. Plugin Hub Compliance
  II. Information Only (Jagex Rules)
  III. Pure, Test-First Core
  IV. Never Block the Client
  V. Polite, Resilient API Use
  VI. Local-Only Player Data
  VII. Simplicity
- Added sections: Platform Constraints; Development Workflow; Governance
- Removed sections: none
- Templates: plan-template.md "Constitution Check" reads this file at runtime; no template
  edits made (out of scope for this command).
- Deferred TODOs: none
-->

# OSRS Merch Constitution

## Core Principles

### I. Plugin Hub Compliance

The plugin MUST stay installable from the RuneLite Plugin Hub.

- Bytecode targets Java 11 (`options.release = 11` in `build.gradle`); no newer language or
  library APIs.
- HTTP, JSON and background work use only the injected `OkHttpClient`, `Gson` and
  `ScheduledExecutorService`. No self-built clients, thread pools or JSON libraries.
- No new runtime dependencies. `compileOnly` (Lombok, RuneLite client) and test-scope
  dependencies (JUnit 4, OkHttp `MockWebServer`) are allowed. Charts are plain Java2D.
- No reflection, JNI, `Unsafe` or bytecode tricks.
- The third-party data source (OSRS Wiki prices API) is disclosed in the README.

Check: `./gradlew build` passes; `runtimeClasspath` adds nothing beyond the RuneLite client;
no `java.lang.reflect` / `native` usage under `src/main`.
Rationale: Hub review rejects any of these; first or second submission approval is a PRD
success metric.

### II. Information Only (Jagex Rules)

The plugin shows information and MUST NOT act in the game for the player.

- No input automation, no menu-entry swaps that place or modify GE offers, no pre-filled
  price or quantity in the GE interface.
- Reading game state (inventory/bank coins, `GrandExchangeOfferChanged`) for display and
  tracking is allowed.
- No features that coordinate trading across players (market-manipulation risk).

Check: no code path writes to GE widgets, injects input, or swaps menu entries.
Rationale: Jagex third-party client rules; a violation risks player bans and Hub removal.

### III. Pure, Test-First Core

Correctness lives in a pure-Java core that is tested without a client.

- `com.osrsmerch.data` and `com.osrsmerch.engine` MUST NOT import `net.runelite.*`.
- Tests use JUnit 4 against recorded API responses in `src/test/resources/fixtures/`; network
  failure paths (403, 5xx, timeout, null prices) use `MockWebServer` or fixture-backed fakes.
  Unit tests never hit the live API.
- GE tax (`GeTax`) and ranking/sizing (`OpportunityEngine`) are written test-first with
  table-driven cases covering every PRD §4 rule: under-50 gp, floor rounding, 5M cap,
  exempt items, and each of the three quantity limits.
- The domain rules in PRD §4 are the specification. A change to a formula changes the test
  first. Tax constants and the exempt set live only in `GeTax`.
- Flip pairing is tested with synthetic offer-event sequences (partial fills, cancels,
  login replays).

Check: `grep -r "import net.runelite" src/main/java/com/osrsmerch/{data,engine}` is empty;
`scripts/dev.sh build` is green.
Rationale: the numbers are the product. A wrong margin is worse than no margin.

### IV. Never Block the Client

The RuneLite client thread and the Swing EDT MUST never wait on I/O or heavy work.

- All network and disk I/O runs on the injected `ScheduledExecutorService`.
- UI updates are applied via `SwingUtilities.invokeLater`; game-state reads follow RuneLite
  client-thread rules.
- Price data is held in immutable snapshots swapped atomically (`AtomicReference`). No
  shared mutable state between poll, engine and UI threads, and no locks on hot paths.
- Budgets: rank the full ~4.7k-item snapshot in < 50 ms; plugin heap < 30 MB.

Check: a timing test ranks the full fixture snapshot in < 50 ms; no visible stutter on
refresh in the dev client.
Rationale: client stutter is the fastest way to get uninstalled.

### V. Polite, Resilient API Use

The OSRS Wiki prices API is the only external host, and it MUST be used politely.

- Every request sends a descriptive `User-Agent` naming the plugin (generic UAs get 403).
- Live data comes from bulk endpoints only (`/mapping`, `/latest`, `/1h`). Per-item calls
  (`/timeseries`) happen only on explicit user action and are cached (5 min).
- Steady-state budget is at most ~2 requests/min (per the PLAN §5 schedule: `/latest` 60 s,
  `/1h` 5 min, `/mapping` once per 24 h from disk cache). Polling pauses when the data is
  not needed.
- Failures back off exponentially (1 → 2 → 4 ... capped at 10 min).
- When the API is down, the plugin keeps working on cached data and shows its age clearly.
  It never shows stale prices as fresh.
- No backend of our own and no other data sources in v1.

Check: request-schedule tests and a manual offline run (API blocked: cached data and a
warning appear).
Rationale: every install polls the Wiki directly; abuse gets the UA blocked for everyone.

### VI. Local-Only Player Data

Nothing about the player leaves their machine.

- Flip history and buy-limit state are stored as JSON under
  `RUNELITE_DIR/osrs-merch/<accountHash>/`, one directory per account.
- Outbound requests carry no player-identifying data (no name, account hash, capital or
  trades). Request URLs and bodies hold only item ids and query parameters.
- `~/.runelite/credentials.properties` values MUST never be read by plugin code, printed,
  logged or committed.
- Logs never contain tokens or account identifiers beyond what RuneLite already logs.

Check: review every outbound request for payload; `git diff` never includes credential files.
Rationale: a PRD non-functional requirement, and part of why there is no backend.

### VII. Simplicity

Write the minimum code that satisfies the current PLAN phase.

- No speculative abstractions, configuration knobs or extension points that the PRD and
  PLAN don't call for. A single implementation gets no interface unless a test needs it.
- Transparent formulas over clever ones: no ML or prediction (a PRD non-goal).
- Prefer the JDK and RuneLite APIs (`ColorScheme`, `ItemManager`, `Notifier`) over custom
  code.

Check: in review, every new type or option traces to an FR or a PLAN task.
Rationale: a small plugin is easier to review for the Hub and easier to keep correct.

## Platform Constraints

- Language/build: Java 11 bytecode, Gradle wrapper, Lombok (`compileOnly`), JUnit 4.12.
- Package root `com.osrsmerch` with the layout in PLAN §2: `data/`, `engine/`, `flips/`,
  `ui/`. Only `flips/` (event adapter), `ui/` and the plugin/config classes may touch
  RuneLite APIs.
- RuneLite version is never hardcoded. `build.gradle` reads it from the local clone and
  falls back to `latest.release` only when the clone is absent (Hub CI).
- Config uses `@ConfigGroup("osrsmerch")`. Growing histories go to JSON files, not
  `ConfigManager`.

## Development Workflow

- Build against the local RuneLite clone at `../runelite` (override with `RUNELITE_DIR` or
  `-Prunelite.dir`). Run `scripts/dev.sh sync` after the clone changes version.
- Gradle needs JDK 22 (the default shell JDK 25 fails). `scripts/dev.sh` pins it; raw
  Gradle uses `JAVA_HOME=$(/usr/libexec/java_home -v 22)`.
- Loop: `scripts/dev.sh build` on every change; `scripts/dev.sh run` (or `start`) to see it
  in the dev client.
- Work follows the PLAN §6 phases. A phase is done when its "Verify" criteria pass. UI is
  verified manually in the dev client against a per-phase checklist.
- Conventional commits.

## Governance

- This constitution overrides other practice docs where they conflict. `CLAUDE.md` holds
  day-to-day operational guidance and MUST stay consistent with it.
- Every spec, plan and task list is checked against Principles I-VII (the plan's
  "Constitution Check"). A violation needs a written justification in the plan's
  Complexity Tracking, or it is removed.
- Amendments: edit this file with a Sync Impact Report, bump the version and update
  "Last Amended".
- Versioning (semver): MAJOR removes or redefines a principle; MINOR adds a principle or
  section or materially expands one; PATCH clarifies wording.
- External rules win: if Plugin Hub or Jagex rules change, amend Principles I/II to match
  before the next release.

**Version**: 1.0.0 | **Ratified**: 2026-12-13 | **Last Amended**: 2026-12-13
