/**
 * Resolves which repository a Bash command's git subcommand runs against.
 *
 * Hooks must not assume CLAUDE_PROJECT_DIR: sessions commit from git worktrees and scratch
 * clones via `cd <dir> && git ...` or `git -C <dir> ...`, and checking the main checkout instead
 * lints, scans or guards the wrong index and branch.
 */

const { execFileSync } = require("child_process");
const os = require("os");
const path = require("path");

/**
 * Returns the top-level directory of the repo that the first segment of [cmd] matching
 * [gitPattern] runs in, following earlier `cd` segments and any `git -C`. Falls back to the
 * hook's own cwd when it cannot tell.
 */
function gitTargetDir(payload, cmd, gitPattern) {
  const hit = segmentsWithDirs(payload, cmd).find((seg) => gitPattern.test(seg.part));
  const dir = hit ? hit.dir : payload.cwd || process.env.CLAUDE_PROJECT_DIR || process.cwd();
  return topLevel(dir) || dir;
}

/**
 * Splits [cmd] on shell chaining and pairs each segment with the directory it runs in, so a
 * hook that checks every git segment can check each against its own repo.
 */
function segmentsWithDirs(payload, cmd) {
  let dir = payload.cwd || process.env.CLAUDE_PROJECT_DIR || process.cwd();
  const out = [];
  for (const raw of cmd.split(/&&|\|\||;|\n/)) {
    const part = raw.trim();
    const cd = /^(?:builtin\s+)?(?:cd|pushd)\s+(.+)$/.exec(part);
    if (cd) {
      dir = resolveDir(dir, unquote(cd[1].trim()));
      continue;
    }
    const c = /\bgit\s+-C\s+("[^"]+"|'[^']+'|\S+)/.exec(part);
    out.push({ part, dir: c ? resolveDir(dir, unquote(c[1])) : dir });
  }
  return out;
}

function resolveDir(base, target) {
  if (target === "~" || target.startsWith("~/")) target = path.join(os.homedir(), target.slice(1));
  return path.resolve(base, target);
}

function unquote(s) {
  return s.replace(/^(["'])(.*)\1$/, "$2");
}

function topLevel(dir) {
  try {
    return execFileSync("git", ["rev-parse", "--show-toplevel"], {
      cwd: dir,
      encoding: "utf8",
      stdio: ["ignore", "pipe", "ignore"],
    }).trim();
  } catch {
    return null;
  }
}

module.exports = { gitTargetDir, segmentsWithDirs, topLevel };
