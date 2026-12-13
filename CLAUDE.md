# OSRS Merch — RuneLite plugin

RuneLite Plugin Hub plugin that ranks Grand Exchange flips by realistic profit (OSRS Wiki real-time prices API).
Spec and roadmap: `PRD.html`, `PLAN.html`.

## Local RuneLite clone — always use it

- Clone: `../runelite` (`/Users/mcerovski/projects/runescape/runelite`, upstream `runelite/runelite` master). Override with `RUNELITE_DIR=...` / `-Prunelite.dir=...`.
- `build.gradle` reads `project.build.version` from `../runelite/gradle.properties` and compiles against that version from `mavenLocal()`. Never hardcode a RuneLite version; falls back to `latest.release` only when the clone is absent (Hub CI).
- Sibling dirs for reference: `../example-plugin` (official template), `../plugin-hub` (submission repo), `../plugins/quest-helper` (real-world plugin example).

## JDK

- Default shell JDK (sdkman) is 25 — Gradle in both repos can't run on it. Use Temurin 22: `scripts/dev.sh` pins it (`DEV_JAVA_HOME` overrides).
- For raw gradle: `JAVA_HOME=$(/usr/libexec/java_home -v 22) ./gradlew ...`
- Plugin bytecode targets Java 11 (`options.release = 11`), as the Plugin Hub requires.

## Commands (`scripts/dev.sh <cmd>`)

| Cmd | What it does | When |
|---|---|---|
| `sync` | Publishes the clone (`runelite-api`, `client`, `jshell`) to `~/.m2` + builds its shaded client jar | After `git pull` in `../runelite` (version bump) or first setup |
| `build` | Compile + unit tests | Every change |
| `deploy` | Plugin jar → `~/.runelite/sideloaded-plugins/osrs-merch.jar` | Before `client` |
| `client` | Launches the clone's shaded client with `--developer-mode --debug` (sideloads the jar) | Test the deployed build |
| `start` | `deploy` + `client` | Usual "run it in the real client" loop |
| `run` | `./gradlew run`: dev client with the plugin loaded as builtin (no sideload step) | Fastest iteration |
| `creds` | Refresh Jagex login tokens from a Jagex-Launcher RuneLite, then close it | Dev client login gives 401 |

Verify a run: client log (stdout or `~/.runelite/logs/client.log`) shows `Side-loading plugin .../osrs-merch.jar` and `OSRS Merch started`.

## Gotchas

- Sideloading only works with `--developer-mode` on a client **not** started by the launcher — i.e. the clone's jar, not the installed RuneLite app.
- macOS needs `--add-exports=java.desktop/com.apple.eawt[.event]=ALL-UNNAMED` (already in `dev.sh` and the `run` task); without them startup dies in `OSXFullScreenAdapter`.
- `Unable to download external plugins` in the log is expected: a SNAPSHOT dev client can't load Plugin Hub plugins (117HD etc.).
- Jagex account login in the dev client uses `~/.runelite/credentials.properties`. Never print or commit its values.
- **401 Unauthorized on login** = stale session token. Fix: start RuneLite from the Jagex Launcher (user clicks Play), then `scripts/dev.sh creds` (copies the `JX_*` env vars from that process into the file and closes it), then `scripts/dev.sh start`.
- Don't use `--insecure-write-credentials` via launcher `settings.json` `clientArguments`: the Jagex Launcher passes its install path (split on spaces) as non-option args, and `LauncherSettings.apply()` replaces `clientArguments` with them, so the flag never reaches the client.
- Only one client per account: close the official one before starting the dev client.

## Plugin Hub constraints

- Use injected `OkHttpClient`, `Gson`, `ScheduledExecutorService`; no new dependencies without Hub approval; no reflection/JNI.
- Information only: never automate or pre-fill GE offers (Jagex third-party rules).
- Wiki API needs a descriptive `User-Agent` (generic UAs get 403).

## Workflow

- Work directly on `main`; commit and push without asking (owner's explicit preference). Conventional commits.
- Follow the phases in `PLAN.html`; engine code (`data/`, `engine/`) stays free of `net.runelite` imports so it's unit-testable.
