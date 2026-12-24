#!/usr/bin/env bash
#
# Build the Evenly iOS app and run it on an iOS Simulator from a small shared pool.
#
# This drives `xcodebuild`, whose "Run Script" build phase invokes Gradle to compile the shared
# Kotlin/Native framework first — so this single command builds BOTH the shared module and the
# Swift host, then installs + launches the app.
#
# Used by the Android Studio "iOS App (Simulator)" run configuration, and runnable on its own:
#     ./run-ios-sim.sh                       # build + run on a simulator from the shared pool
#     ./run-ios-sim.sh shutdown              # shut this checkout's simulator down (frees ~1-2 GB)
#     SIM_UDID=<udid> ./run-ios-sim.sh       # use a specific existing simulator instead
#     SIM_NAME="iPhone 16" ./run-ios-sim.sh  # device model used when a pool simulator is first created
#     EVENLY_SIM_POOL_MAX=4 ./run-ios-sim.sh # most pool simulators that may exist (default 6)
#     CONFIG=Release ./run-ios-sim.sh        # Release build instead of Debug
#     EVENLY_BUILD_SLOTS=1 ./run-ios-sim.sh  # how many of these builds may run at once machine-wide
#     SIGNED_OUT=1 ./run-ios-sim.sh          # launch without the debug auto sign-in
#     DEBUG_EMAIL=steve@sharecost.test ./run-ios-sim.sh  # auto sign-in as another test account (password test1234)
#
# Debug launches sign in automatically as claude@sharecost.test (debug-only password sign-in, see
# platform/DebugLaunchLogin.kt), so no session ever taps through the sign-in screen. It only applies to a
# signed-out launch: a session already on the simulator is kept, whatever account it is.
#
# One simulator per active checkout, drawn from a fixed pool: several agent sessions run in separate git
# worktrees, and when they all used "whichever simulator is booted" they installed over each other's app,
# and a launch from one tore the Metal surface out from under another mid-draw (a fake
# SurfaceMetalRedrawer crash). So a checkout never shares a simulator with another live one. The pool
# (Evenly-sim-1 … Evenly-sim-$EVENLY_SIM_POOL_MAX) replaced one simulator per checkout because the Claude
# app asks for access per simulator: a new simulator for every worktree meant a new prompt for every
# session, while a fixed pool is approved once ("Always allow") per simulator.
#
# Leases live in $POOL_DIR/<n> and hold the checkout path. A checkout keeps its slot across runs. A slot
# is free for another checkout once its simulator is shut down or its checkout folder is gone; a booted
# simulator counts as in use, since sessions leave the app running for the owner to check.
#
# Simulators left from the old scheme ("Evenly-<checkout folder>") are deleted once they are shut down.
#
# Build slots: each build runs the Kotlin/Native compiler in a multi-GB Gradle daemon. On a 16 GB Mac,
# more than two at once pushes the machine into swap and every build slows down, so builds beyond
# EVENLY_BUILD_SLOTS wait for a free slot. Install/launch run outside the slot.
#
set -euo pipefail

PROJECT="iosApp.xcodeproj"
SCHEME="iosApp"
CONFIG="${CONFIG:-Debug}"
BUNDLE_ID="app.splitevenly"   # PRODUCT_BUNDLE_IDENTIFIER (TEAM_ID empty → no suffix)
SIM_NAME="${SIM_NAME:-iPhone 17 Pro}"
DERIVED="build/dd"
BUILD_SLOTS="${EVENLY_BUILD_SLOTS:-2}"
SLOTS_DIR="$HOME/Library/Caches/app.splitevenly/build-slots"

cd "$(dirname "$0")"

CHECKOUT_PATH="$(git rev-parse --show-toplevel 2>/dev/null || (cd .. && pwd))"
CHECKOUT="$(basename "$CHECKOUT_PATH")"
POOL_PREFIX="Evenly-sim-"
POOL_MAX="${EVENLY_SIM_POOL_MAX:-6}"
POOL_DIR="$HOME/Library/Caches/app.splitevenly/sim-pool"

HELD=""
release_locks() { for d in $HELD; do rm -rf "$d"; done; HELD=""; }
trap release_locks EXIT
# On a signal, stop the build and exit (which runs the EXIT trap). Without the explicit exit, bash resumes
# after the handler; without killing BUILD_PID, an orphaned xcodebuild keeps holding Xcode's build.db lock.
BUILD_PID=""
trap '[ -n "$BUILD_PID" ] && kill "$BUILD_PID" 2>/dev/null; exit 130' INT TERM

# Takes a directory lock (mkdir is atomic). A lock whose owner process is gone is reclaimed first, so a
# killed build never wedges the queue.
take_lock() {
  local pid; pid="$(cat "$1/pid" 2>/dev/null || true)"
  if [ -n "$pid" ] && ! kill -0 "$pid" 2>/dev/null; then rm -rf "$1"; fi
  mkdir "$1" 2>/dev/null || return 1
  echo $$ > "$1/pid"; echo "$CHECKOUT (pid $$)" > "$1/owner"; HELD="$HELD $1"
}

# Blocks until one of the given lock dirs is taken; $1 is the message shown while waiting.
wait_for_lock() {
  local msg="$1"; shift
  local announced=""
  while :; do
    for d in "$@"; do take_lock "$d" && return; done
    if [ -z "$announced" ]; then
      local owners=""; for d in "$@"; do owners="$owners$(cat "$d/owner" 2>/dev/null || true); "; done
      echo "  $msg (held by: ${owners%; }); waiting…"
      announced=1
    fi
    sleep 5
  done
}

# Prints "name|udid|state" for every available simulator whose name starts with "Evenly-".
evenly_sims() {
  xcrun simctl list devices available | awk '
    { line = $0; sub(/^ +/, "", line)
      if (index(line, "Evenly-") != 1) next
      if (!match(line, / \([0-9A-Fa-f-]{36}\) \(/)) next
      name = substr(line, 1, RSTART - 1); udid = substr(line, RSTART + 2, 36)
      state = substr(line, RSTART + RLENGTH); sub(/\).*/, "", state)
      print name "|" udid "|" state }'
}

# Prints the $SIMS row for the simulator named exactly $1, or nothing.
sim_row() { printf '%s\n' "$SIMS" | awk -F'|' -v n="$1" '$1 == n { print; exit }'; }

# Prints the pool slot number this checkout holds, or nothing.
held_slot() {
  local f
  for f in "$POOL_DIR"/[0-9]*; do
    if [ -f "$f" ] && [ "$(cat "$f")" = "$CHECKOUT_PATH" ]; then basename "$f"; return 0; fi
  done
  return 0
}

# Sets SLOT, SIM_LABEL and UDID, creating the slot's simulator if needed. Caller holds the pool lock.
pick_pool_sim() {
  local n row owner
  SIMS="$(evenly_sims)"
  SLOT="$(held_slot)"
  if [ -z "$SLOT" ]; then   # an existing slot that no live checkout is using
    for n in $(seq 1 "$POOL_MAX"); do
      row="$(sim_row "$POOL_PREFIX$n")"; [ -n "$row" ] || continue
      owner="$(cat "$POOL_DIR/$n" 2>/dev/null || true)"
      if [ "${row##*|}" = "Shutdown" ] || [ -z "$owner" ] || [ ! -d "$owner" ]; then SLOT=$n; break; fi
    done
  fi
  if [ -z "$SLOT" ]; then   # otherwise the lowest slot that has no simulator yet
    for n in $(seq 1 "$POOL_MAX"); do
      if [ -z "$(sim_row "$POOL_PREFIX$n")" ]; then SLOT=$n; break; fi
    done
  fi
  if [ -z "$SLOT" ]; then
    echo "✗ All $POOL_MAX pool simulators are booted by other checkouts:"
    for n in $(seq 1 "$POOL_MAX"); do echo "    $POOL_PREFIX$n: $(cat "$POOL_DIR/$n" 2>/dev/null || echo '?')"; done
    echo "  Run ./run-ios-sim.sh shutdown in a checkout that is done with its simulator, or raise EVENLY_SIM_POOL_MAX."
    exit 1
  fi
  SIM_LABEL="$POOL_PREFIX$SLOT"
  row="$(sim_row "$SIM_LABEL")"
  if [ -n "$row" ]; then
    UDID="$(printf '%s' "$row" | cut -d'|' -f2)"
  else
    echo "  Creating $SIM_LABEL ($SIM_NAME, newest installed iOS runtime)"
    UDID="$(xcrun simctl create "$SIM_LABEL" "$SIM_NAME")" \
      || { echo "✗ Could not create a '$SIM_NAME' simulator. Set SIM_NAME to a model from 'xcrun simctl list devicetypes'."; exit 1; }
    echo "  First use of $SIM_LABEL: the Claude app asks once for access; choose Always allow."
  fi
  echo "$CHECKOUT_PATH" > "$POOL_DIR/$SLOT"
}

# Deletes shut-down simulators left from the per-checkout scheme ("Evenly-<folder>"). Booted ones are
# still in use by a session and are left until a later run finds them shut down.
delete_legacy_sims() {
  printf '%s\n' "$SIMS" | while IFS='|' read -r name udid state; do
    [ -n "$name" ] && [ "$state" = "Shutdown" ] || continue
    [[ "$name" =~ ^Evenly-sim-[0-9]+$ ]] && continue
    if xcrun simctl delete "$udid" 2>/dev/null; then echo "  Deleted old per-checkout simulator $name"; fi
  done || true
}

mkdir -p "$POOL_DIR"

if [ "${1:-}" = "shutdown" ]; then
  SLOT="$(held_slot)"
  [ -n "$SLOT" ] || { echo "This checkout holds no pool simulator."; exit 0; }
  SIMS="$(evenly_sims)"; ROW="$(sim_row "$POOL_PREFIX$SLOT")"
  [ -n "$ROW" ] || { echo "No simulator named $POOL_PREFIX$SLOT."; exit 0; }
  xcrun simctl shutdown "$(printf '%s' "$ROW" | cut -d'|' -f2)" 2>/dev/null || true
  echo "✓ Shut down $POOL_PREFIX$SLOT; other checkouts may now use it"
  exit 0
fi

echo "▸ Selecting simulator…"
if [ -n "${SIM_UDID:-}" ]; then
  UDID="$SIM_UDID"; SIM_LABEL="SIM_UDID"
else
  wait_for_lock "Another run is choosing a simulator" "$POOL_DIR/.lock"
  pick_pool_sim
  # Boot before releasing the lock: until it is booted, a slot looks free to the next run.
  xcrun simctl boot "$UDID" 2>/dev/null || true   # no-op if already booted
  delete_legacy_sims
  release_locks
fi
echo "  Using $SIM_LABEL ($UDID)"

xcrun simctl boot "$UDID" 2>/dev/null || true   # no-op if already booted (it is, unless SIM_UDID)
open -a Simulator || true   # headless hosts have no Simulator.app on the path

# Two builds in one checkout share build/dd and fail on Xcode's build.db lock, so serialize those first,
# then take one of the machine-wide slots.
mkdir -p "$SLOTS_DIR"
wait_for_lock "Another build is running in this checkout" "$SLOTS_DIR/checkout-$CHECKOUT"
SLOT_DIRS=""; for i in $(seq 1 "$BUILD_SLOTS"); do SLOT_DIRS="$SLOT_DIRS $SLOTS_DIR/slot$i"; done
# shellcheck disable=SC2086  # word-splitting SLOT_DIRS is intended; paths contain no spaces
wait_for_lock "All $BUILD_SLOTS build slots are busy" $SLOT_DIRS
echo "▸ Building $SCHEME ($CONFIG) — also compiles the shared Kotlin framework…"
xcrun xcodebuild \
  -project "$PROJECT" \
  -scheme "$SCHEME" \
  -configuration "$CONFIG" \
  -sdk iphonesimulator \
  -destination "id=$UDID" \
  -derivedDataPath "$DERIVED" \
  -quiet \
  build &
BUILD_PID=$!
wait "$BUILD_PID"   # backgrounded + wait so a signal is handled now, not after the build finishes
BUILD_PID=""
release_locks

APP="$(/usr/bin/find "$DERIVED/Build/Products/$CONFIG-iphonesimulator" -maxdepth 1 -name '*.app' | head -n1)"
[ -n "$APP" ] || { echo "✗ Built .app not found under $DERIVED"; exit 1; }

echo "▸ Installing $(basename "$APP")"
xcrun simctl install "$UDID" "$APP"

echo "▸ Launching $BUNDLE_ID"
# Capture the app's stdout/stderr. A plain `simctl launch` throws both away, and Kotlin/Native prints
# "Uncaught Kotlin exception: …" to stderr before it aborts — without this, a crash leaves only an .ips
# whose backtrace stops at Compose's SurfaceMetalRedrawer.draw, with the actual exception nowhere on disk.
# --console-pty stays attached for the life of the app, so it runs detached and the shell returns.
# Per-checkout file so parallel sessions don't truncate each other's log.
CONSOLE_LOG="${CONSOLE_LOG:-${TMPDIR:-/tmp}/evenly-console-$CHECKOUT.log}"
: > "$CONSOLE_LOG"
LAUNCH_ARGS=()
if [ "$CONFIG" = "Debug" ] && [ -z "${SIGNED_OUT:-}" ]; then
  LAUNCH_ARGS=(-debugEmail "${DEBUG_EMAIL:-claude@sharecost.test}" -debugPassword "${DEBUG_PASSWORD:-test1234}")
fi
nohup xcrun simctl launch --console-pty --terminate-running-process "$UDID" "$BUNDLE_ID" ${LAUNCH_ARGS[@]+"${LAUNCH_ARGS[@]}"} >"$CONSOLE_LOG" 2>&1 &
# Wait for the app to register with launchd before claiming success. Poll rather than sleep-once: under
# --console-pty it routinely takes >2s to appear, and a single early sample reports a false failure.
UP=""
for _ in $(seq 1 15); do
  if xcrun simctl spawn "$UDID" launchctl list 2>/dev/null | grep -q "UIKitApplication:$BUNDLE_ID"; then
    UP=1; break
  fi
  sleep 1
done
if [ -z "$UP" ]; then
  echo "✗ App did not stay up. Console output:"; cat "$CONSOLE_LOG"; exit 1
fi
echo "✓ Running on $SIM_LABEL ($UDID)"
echo "  Console (Kotlin exceptions land here): $CONSOLE_LOG"
echo "  Done with it? ./run-ios-sim.sh shutdown frees its memory."
