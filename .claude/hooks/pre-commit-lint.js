#!/usr/bin/env node
/**
 * pre-commit-lint: on `git commit`, runs ktlint --format (auto-fix, re-staged) then detekt
 * against staged Kotlin files. If detekt finds issues on lines this commit changes, it denies
 * the commit and hands the findings back to the agent to fix and retry. No human prompt.
 * Style/static-analysis correctness shouldn't cost an LLM judgment call (AI_WORKFLOW_PLAYBOOK.md §2).
 *
 * Runs once, at a stable point (pre-commit), not on every Write/Edit: a post-write
 * auto-format races with in-progress Edit calls (the tool's old_string can stop matching
 * after a silent reformat) and with any other session editing the same file concurrently.
 *
 * Findings are scoped to the staged diff's changed lines, not whole files. A denial must be
 * something the agent can fix within this commit; pre-existing debt elsewhere in a touched file
 * (or anywhere in the tree) would otherwise block every commit. The baseline still grandfathers
 * known debt on top of that.
 *
 * ktlint only rewrites files with no unstaged changes: re-staging a partially staged file would
 * pull unstaged hunks (possibly another session's work) into the commit.
 */

const { execFileSync } = require("child_process");
const path = require("path");
const { gitTargetDir } = require("./lib/git-target");

let raw = "";
process.stdin.on("data", (d) => (raw += d));
process.stdin.on("end", () => {
  let payload;
  try {
    payload = JSON.parse(raw);
  } catch {
    process.exit(0);
  }

  if (payload.tool_name !== "Bash") process.exit(0);
  const cmd = (payload.tool_input || {}).command || "";
  if (!/\bgit\s+(?:-C\s+\S+\s+)?commit\b/.test(cmd)) process.exit(0);
  if (/--no-verify\b/.test(cmd)) process.exit(0);

  const cwd = gitTargetDir(payload, cmd, /\bgit\s+(?:-C\s+\S+\s+)?commit\b/);

  let staged;
  try {
    staged = git(cwd, ["diff", "--cached", "--name-only", "--diff-filter=ACMR"])
      .split("\n")
      .filter((f) => f.endsWith(".kt"));
  } catch {
    process.exit(0);
  }
  if (staged.length === 0) process.exit(0);

  if (!hasBinary("ktlint") || !hasBinary("detekt")) {
    emit({
      hookEventName: "PreToolUse",
      additionalContext:
        "pre-commit-lint: ktlint and/or detekt not found on PATH, skipped. Install both " +
        "(`brew install ktlint detekt`) to restore this check.",
    });
    return;
  }

  // 1. ktlint --format on fully staged files only, then re-stage them.
  let partlyStaged = new Set();
  try {
    partlyStaged = new Set(git(cwd, ["diff", "--name-only"]).split("\n").filter(Boolean));
  } catch {
    // If unstaged state is unknown, format nothing rather than risk staging stray hunks.
    partlyStaged = new Set(staged);
  }
  const formattable = staged.filter((f) => !partlyStaged.has(f));
  if (formattable.length > 0) {
    try {
      execFileSync("ktlint", ["--format", ...formattable], { cwd, stdio: "pipe" });
    } catch {
      // Non-zero when it fixed something or found unfixable issues; either way, continue.
    }
    try {
      execFileSync("git", ["add", "--", ...formattable], { cwd, stdio: "pipe" });
    } catch {
      // best-effort re-stage
    }
  }

  // 2. detekt on the staged files, then keep only findings on changed lines.
  // The hook's own config, not the target repo's: a worktree cut from an older commit may lack it.
  const configDir = path.resolve(__dirname, "../config");
  let detektOutput = "";
  let exitCode = 0;
  try {
    execFileSync(
      "detekt",
      [
        "--input",
        staged.map((f) => path.resolve(cwd, f)).join(","),
        "--config",
        path.join(configDir, "detekt.yml"),
        "--build-upon-default-config",
        "--baseline",
        path.join(configDir, "detekt-baseline.xml"),
      ],
      { cwd, stdio: "pipe" }
    );
  } catch (e) {
    exitCode = e.status;
    detektOutput = ((e.stdout || "") + (e.stderr || "")).toString();
  }
  if (exitCode === 0) process.exit(0);
  if (exitCode !== 2) {
    // 1 = detekt crashed, 3 = bad config. Not the commit's fault; don't block on it.
    emit({
      hookEventName: "PreToolUse",
      additionalContext:
        `pre-commit-lint: detekt failed to run (exit ${exitCode}), check skipped:\n` +
        detektOutput.split("\n").slice(0, 15).join("\n"),
    });
    return;
  }

  const changed = changedLines(cwd, staged);
  const findings = detektOutput
    .split("\n")
    .map((l) => l.trim())
    .filter((l) => {
      const m = /^(.+\.kt):(\d+):\d+: /.exec(l);
      if (!m) return false;
      const rel = path.relative(path.resolve(cwd), m[1]);
      const lines = changed.get(rel);
      return lines !== undefined && (lines === "all" || lines.has(Number(m[2])));
    })
    .map((l) => l.replace(path.resolve(cwd) + path.sep, ""));

  if (findings.length === 0) process.exit(0);

  const shown = findings.slice(0, 40);
  const more = findings.length > shown.length ? `\n...and ${findings.length - shown.length} more.` : "";
  emit({
    hookEventName: "PreToolUse",
    permissionDecision: "deny",
    permissionDecisionReason:
      `pre-commit-lint: commit blocked. detekt found ${findings.length} issue(s) on lines this ` +
      `commit changes:\n\n${shown.join("\n")}${more}\n\n` +
      `Fix them, stage the fixes, and run the same commit again. If a rule genuinely shouldn't ` +
      `apply, add an inline @Suppress("RuleName") with a one-line reason instead of editing the ` +
      `baseline. Keep the fix within this commit's scope. ktlint has already reformatted the ` +
      `fully staged files.`,
  });
});

/** Maps each staged file to the line numbers its staged diff adds or changes ("all" for new files). */
function changedLines(cwd, files) {
  const result = new Map();
  let diff = "";
  try {
    diff = git(cwd, ["diff", "--cached", "-U0", "--diff-filter=ACMR", "--", ...files]);
  } catch {
    // Unknown diff: fall back to whole files, so the check over-reports rather than skips.
    files.forEach((f) => result.set(f, "all"));
    return result;
  }
  let current = null;
  for (const line of diff.split("\n")) {
    if (line.startsWith("+++ ")) {
      const name = line.slice(4).replace(/^b\//, "");
      current = name === "/dev/null" ? null : name;
      if (current && !result.has(current)) result.set(current, new Set());
    } else if (current && line.startsWith("@@")) {
      const m = /\+(\d+)(?:,(\d+))? @@/.exec(line);
      if (!m) continue;
      const start = Number(m[1]);
      const count = m[2] === undefined ? 1 : Number(m[2]);
      const set = result.get(current);
      for (let i = start; i < start + count; i++) set.add(i);
    }
  }
  try {
    git(cwd, ["diff", "--cached", "--name-only", "--diff-filter=A", "--", ...files])
      .split("\n")
      .filter(Boolean)
      .forEach((f) => result.set(f, "all"));
  } catch {
    // new-file detection is a refinement only
  }
  return result;
}

function git(cwd, args) {
  return execFileSync("git", args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
}

function emit(hookSpecificOutput) {
  process.stdout.write(JSON.stringify({ hookSpecificOutput }));
}

function hasBinary(name) {
  try {
    execFileSync("which", [name], { stdio: "pipe" });
    return true;
  } catch {
    return false;
  }
}
