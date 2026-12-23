#!/usr/bin/env bash
# Hands a coding task to Codex in its own worktree and keeps the session so review notes can go back to it.
# Codex never commits: its sandbox cannot write the worktree's git dir, so commits happen in Claude's session.
# The model and reasoning effort always come from the brief's "## Codex run" section, never from
# ~/.codex/config.toml, so every run is a recorded, deliberate choice.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage:
  codex-handoff.sh start  <slug> <brief.md> [base-ref]             new worktree + branch codex/<slug>, run Codex
  codex-handoff.sh resume <slug> <notes.md> [model effort reason]  send review notes to the same session;
                                                                   pass model/effort/reason only to escalate
  codex-handoff.sh status <slug>                                   branch, changed files, session, runs, report

The brief must contain:
  ## Codex run
  model: <slug from ~/.codex/models_cache.json>
  effort: <a reasoning level that model supports>
  why: <one line: what about the task drove this choice>
Base ref defaults to main.
EOF
  exit 2
}

[[ $# -ge 2 ]] || usage
cmd=$1
slug=$2
[[ $slug =~ ^[a-z0-9][a-z0-9-]*$ ]] || { echo "slug must be lowercase letters, digits and dashes" >&2; exit 2; }

common_dir=$(git rev-parse --path-format=absolute --git-common-dir)
REPO=$(dirname "$common_dir")
STATE="$REPO/.claude/handoffs/$slug"
WT="$REPO/.claude/worktrees/codex-$slug"
BRANCH="codex/$slug"
MODELS="$HOME/.codex/models_cache.json"
DEFAULT_MODEL="gpt-6.2-sol"

# Reads "key: value" from the brief's "## Codex run" section.
run_field() {
  awk -v key="$2" '
    /^## /{ insec = ($0 ~ /^## Codex run/) ; next }
    insec && tolower($0) ~ "^" key ":" { sub("^[^:]*:[ \t]*", ""); print; exit }
  ' "$1"
}

validate_choice() {
  local model=$1 effort=$2
  [[ -n $model && -n $effort ]] || { echo "brief needs '## Codex run' with model: and effort:" >&2; exit 1; }
  [[ -f $MODELS ]] || { echo "no $MODELS; open the Codex app once to refresh it" >&2; exit 1; }
  local levels
  levels=$(jq -r --arg m "$model" '.models[] | select(.slug == $m) | (.supported_reasoning_levels // []) | map(.effort // .) | join(" ")' "$MODELS")
  [[ -n $levels ]] || { echo "model '$model' is not in $MODELS" >&2; exit 1; }
  [[ " $levels " == *" $effort "* ]] || { echo "model '$model' supports: $levels (not '$effort')" >&2; exit 1; }
  # The owner's Codex usage is limited; anything but Sol needs their explicit yes for this run.
  if [[ $model != "$DEFAULT_MODEL" && ${OWNER_APPROVED_MODEL:-} != "$model" ]]; then
    echo "'$model' needs the owner's yes: ask in chat, then rerun with OWNER_APPROVED_MODEL=$model" >&2
    exit 1
  fi
  # Cap is high: medium for easier tasks, high for hard ones.
  case $effort in low|medium|high) ;;
    *) [[ ${OWNER_APPROVED_MODEL:-} == "$model" ]] || { echo "effort '$effort' is over the high cap; needs the owner's yes (OWNER_APPROVED_MODEL=$model)" >&2; exit 1; } ;;
  esac
}

# Gradle and Kotlin/Native caches live outside the worktree; without them builds fail inside the sandbox.
set_overrides() {
  OVR=(
    -m "$1"
    -c "model_reasoning_effort=\"$2\""
    -c 'sandbox_mode="workspace-write"'
    -c 'approval_policy="never"'
    -c "sandbox_workspace_write.writable_roots=[\"$HOME/.gradle\",\"$HOME/.konan\"]"
    -c 'sandbox_workspace_write.network_access=true'
  )
}

next_n() {
  local n=1
  while [[ -e "$STATE/report-$n.md" ]]; do n=$((n + 1)); done
  echo "$n"
}

record_run() {
  printf 'run %s: model=%s effort=%s why=%s\n' "$1" "$2" "$3" "$4" >> "$STATE/runs.log"
  printf '%s\n%s\n' "$2" "$3" > "$STATE/current-model"
}

preamble() {
  cat <<'EOF'
You are implementing a handoff brief in the Evenly repo (Kotlin Multiplatform, Android + iOS only).
Claude, another agent, wrote the brief. It will review your diff, run it on a simulator and commit it.

Rules:
- Do NOT run git commit, push, checkout, switch, stash, reset or rebase. Leave every change uncommitted.
- Before editing, read AGENTS.md and every file under "Read first". Nested AGENTS.md files are not
  loaded for you automatically: open each one the brief names, plus the nearest AGENTS.md of any
  directory you edit.
- Stay inside "Files to change" unless something else must change to compile; list any such file.
- No em dashes (U+2014) inside Kotlin string literals. commonMain must not use JVM-only APIs
  (java.*, String.format, System.currentTimeMillis, synchronized, and similar).
- Never touch secrets, local.properties, or run anything against the production Supabase project.
- Run every command under "Verify" from code/. If one fails and you cannot fix it, stop and report
  the failure.

End with a report in exactly this shape:
## Changed files
## Verify results
(each command: pass or fail; for a failure, the first error)
## Deviations from the brief
## Open questions

--- BRIEF ---
EOF
}

case $cmd in
  start)
    [[ $# -ge 3 ]] || usage
    brief=$3
    base=${4:-main}
    [[ -f $brief ]] || { echo "no brief at $brief" >&2; exit 1; }
    model=$(run_field "$brief" model)
    effort=$(run_field "$brief" effort)
    why=$(run_field "$brief" why)
    validate_choice "$model" "$effort"
    [[ -n $why ]] || { echo "brief's '## Codex run' needs a why: line" >&2; exit 1; }
    [[ -e $WT ]] && { echo "worktree $WT already exists; use resume, or remove it first" >&2; exit 1; }
    mkdir -p "$STATE"
    cp "$brief" "$STATE/brief.md"
    git -C "$REPO" worktree add -b "$BRANCH" "$WT" "$base" >/dev/null
    git -C "$WT" rev-parse HEAD > "$STATE/base"
    # Gitignored, so a fresh worktree lacks it and Gradle cannot find the Android SDK.
    [[ -f "$REPO/code/local.properties" ]] && cp "$REPO/code/local.properties" "$WT/code/local.properties"
    # Also gitignored; the Xcode build fails without it when Claude verifies on the simulator.
    plist=code/iosApp/iosApp/GoogleService-Info.plist
    [[ -f "$REPO/$plist" ]] && cp "$REPO/$plist" "$WT/$plist"
    { preamble; cat "$STATE/brief.md"; } > "$STATE/prompt.md"
    record_run 1 "$model" "$effort" "$why"
    echo "worktree: $WT"
    echo "branch:   $BRANCH (from $base)"
    echo "codex:    $model / $effort ($why)"
    set_overrides "$model" "$effort"
    set +e
    codex exec "${OVR[@]}" -C "$WT" --json -o "$STATE/report-1.md" - \
      < "$STATE/prompt.md" > "$STATE/events-1.jsonl" 2> "$STATE/stderr-1.log"
    status=$?
    set -e
    id=$(jq -r 'select(.type=="thread.started") | .thread_id // empty' "$STATE/events-1.jsonl" 2>/dev/null | head -1 || true)
    [[ -n $id ]] && echo "$id" > "$STATE/session-id"
    echo "report:   $STATE/report-1.md"
    echo "codex exit: $status; session: ${id:-unknown}"
    exit $status
    ;;

  resume)
    [[ $# -ge 3 ]] || usage
    notes=$3
    [[ -f "$STATE/session-id" ]] || { echo "no session recorded for $slug" >&2; exit 1; }
    if [[ $# -ge 6 ]]; then
      model=$4; effort=$5; why=$6
    elif [[ $# -eq 3 ]]; then
      model=$(sed -n 1p "$STATE/current-model"); effort=$(sed -n 2p "$STATE/current-model"); why="same as previous run"
    else
      echo "to escalate, pass all three: model effort reason" >&2; exit 2
    fi
    validate_choice "$model" "$effort"
    n=$(next_n)
    cp "$notes" "$STATE/notes-$n.md"
    record_run "$n" "$model" "$effort" "$why"
    echo "codex: $model / $effort ($why)"
    set_overrides "$model" "$effort"
    cd "$WT"
    set +e
    codex exec resume "${OVR[@]}" --json -o "$STATE/report-$n.md" "$(cat "$STATE/session-id")" - \
      < "$STATE/notes-$n.md" > "$STATE/events-$n.jsonl" 2> "$STATE/stderr-$n.log"
    status=$?
    set -e
    echo "report: $STATE/report-$n.md; codex exit: $status"
    exit $status
    ;;

  status)
    echo "worktree: $WT"
    git -C "$WT" status --short --branch
    echo "session:  $(cat "$STATE/session-id" 2>/dev/null || echo none)"
    cat "$STATE/runs.log" 2>/dev/null || true
    latest=$(ls -t "$STATE"/report-*.md 2>/dev/null | head -1 || true)
    echo "report:   ${latest:-none}"
    ;;

  *) usage ;;
esac
