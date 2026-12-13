#!/usr/bin/env bash
# Dev workflow against the local RuneLite clone (../runelite by default).
#   sync    publish the RuneLite clone to mavenLocal + build its shaded client jar
#   build   compile + test the plugin
#   deploy  build plugin jar -> ~/.runelite/sideloaded-plugins
#   client  launch the RuneLite clone's client in developer mode (sideloads plugins)
#   start   deploy + client
#   run     dev client with the plugin loaded as builtin (fastest loop)
#   creds   refresh Jagex login tokens from a running Jagex-Launcher RuneLite (fixes 401 on login)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUNELITE_DIR="${RUNELITE_DIR:-$ROOT/../runelite}"
RUNELITE_DIR="$(cd "$RUNELITE_DIR" && pwd)"

# RuneLite's / the template's Gradle can't run on JDK 25 (sdkman default); pin 22. Override with DEV_JAVA_HOME.
export JAVA_HOME="${DEV_JAVA_HOME:-$(/usr/libexec/java_home -v 22)}"

rl_version() { sed -n 's/^project.build.version=//p' "$RUNELITE_DIR/gradle.properties"; }

case "${1:-}" in
	sync)
		(cd "$RUNELITE_DIR" && ./gradlew :runelite-api:publishToMavenLocal :client:publishToMavenLocal :jshell:publishToMavenLocal -x test)
		;;
	build)  (cd "$ROOT" && ./gradlew build) ;;
	deploy) (cd "$ROOT" && ./gradlew deploy) ;;
	client)
		JAR="$RUNELITE_DIR/runelite-client/build/libs/client-$(rl_version)-shaded.jar"
		[[ -f "$JAR" ]] || { echo "Missing $JAR — run: $0 sync" >&2; exit 1; }
		# macOS: the launcher normally adds these; without them startup fails on OSXFullScreenAdapter.
		MAC_ARGS=()
		[[ "$(uname)" == Darwin ]] && MAC_ARGS=(--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED --add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED)
		exec "$JAVA_HOME/bin/java" -ea "${MAC_ARGS[@]}" -jar "$JAR" --developer-mode --debug
		;;
	creds)
		# Copy fresh Jagex session tokens from a running Jagex-Launcher RuneLite into ~/.runelite/credentials.properties
		# (what --insecure-write-credentials does; that flag is unusable here because the Jagex Launcher's
		# stray path args override the launcher's clientArguments). Then closes that client.
		PID="$(pgrep -f 'Jagex Launcher/Games/Old School RuneScape/RuneLite' | head -1 || true)"
		[[ -n "$PID" ]] || { echo "Start RuneLite from the Jagex Launcher first, then rerun." >&2; exit 1; }
		ps -E -ww -o command= -p "$PID" | python3 -I -c '
import os, re, sys
s = sys.stdin.read()
keys = ["JX_ACCESS_TOKEN", "JX_CHARACTER_ID", "JX_DISPLAY_NAME", "JX_REFRESH_TOKEN", "JX_SESSION_ID"]
vals = {}
for k in keys:
    m = re.search(r"(?:^| )" + k + r"=(.*?)(?= [A-Za-z_][A-Za-z0-9_]*=|$)", s, re.S)
    if not m: sys.exit("missing " + k)
    vals[k] = m.group(1).strip()
if not vals["JX_SESSION_ID"]: sys.exit("empty JX_SESSION_ID")
p = os.path.expanduser("~/.runelite/credentials.properties")
fd = os.open(p, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w") as f:
    f.write("#Do not share this file\n")
    for k in keys: f.write(k + "=" + vals[k] + "\n")
print("credentials refreshed for", vals["JX_DISPLAY_NAME"])
'
		kill -TERM "$PID"
		;;
	start)  "$0" deploy && "$0" client ;;
	run)    (cd "$ROOT" && ./gradlew run) ;;
	*) sed -n '2,9p' "$0"; exit 1 ;;
esac
