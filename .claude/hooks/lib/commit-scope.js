/**
 * Works out which files a `git commit` command will record, and where their content comes from.
 *
 * Commit hooks used to read only `git diff --cached`, so `git commit -a` and
 * `git commit -- <files>` (which commit working-tree content, staged or not) skipped every check.
 *
 * - Plain commit: the index. mode "index", diff with `--cached`.
 * - `-a` / `--all`: every tracked change. mode "worktree", diff against HEAD.
 * - Pathspecs (`--only`, the default with paths) or `-i`: those paths' working-tree content
 *   (plus the index, for -i). mode "worktree", diff against HEAD.
 */

const { execFileSync } = require("child_process");
const { segmentsWithDirs, topLevel } = require("./git-target");

const COMMIT = /\bgit\s+(?:-C\s+\S+\s+)?commit\b/;

// Options whose value can be the next word.
const LONG_WITH_VALUE = new Set([
  "--message", "--file", "--author", "--date", "--reuse-message", "--reedit-message", "--fixup",
  "--squash", "--template", "--trailer", "--cleanup", "--pathspec-from-file",
]);
const SHORT_WITH_VALUE = new Set(["m", "F", "C", "c", "t"]);

/** Returns null when [cmd] has no git commit, or {dir, mode, files, diffArgs} for its first one. */
function commitScope(payload, cmd) {
  const seg = segmentsWithDirs(payload, cmd).find((s) => COMMIT.test(s.part));
  if (!seg) return null;
  const dir = topLevel(seg.dir) || seg.dir;
  const { all, include, paths } = parseCommitArgs(seg.part);

  const git = (args, cwd = dir) =>
    execFileSync("git", args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] })
      .split("\n")
      .filter(Boolean);

  if (!all && paths.length === 0) {
    return {
      dir,
      mode: "index",
      files: git(["diff", "--cached", "--name-only", "--diff-filter=ACMR"]),
      deleted: git(["diff", "--cached", "--name-only", "--diff-filter=D"]),
      diffArgs: ["diff", "--cached"],
    };
  }

  // Pathspecs resolve against the directory the command runs in; output is repo-root relative.
  const spec = paths.length > 0 ? ["--", ...paths] : [];
  const files = new Set(git(["diff", "HEAD", "--name-only", "--diff-filter=ACMR", ...spec], seg.dir));
  const deleted = new Set(git(["diff", "HEAD", "--name-only", "--diff-filter=D", ...spec], seg.dir));
  if (include || all) {
    git(["diff", "--cached", "--name-only", "--diff-filter=ACMR"]).forEach((f) => files.add(f));
    git(["diff", "--cached", "--name-only", "--diff-filter=D"]).forEach((f) => deleted.add(f));
  }
  return { dir, mode: "worktree", files: [...files], deleted: [...deleted], diffArgs: ["diff", "HEAD"] };
}

/** Reads -a, -i and pathspecs from one `git ... commit ...` segment. Stops at a heredoc or redirect. */
function parseCommitArgs(part) {
  const words = shellWords(part);
  const at = words.indexOf("commit");
  let all = false;
  let include = false;
  const paths = [];
  for (let i = at + 1; i < words.length; i++) {
    const w = words[i];
    if (/^(<<|<|>|\|)/.test(w)) break;
    if (w === "--") {
      paths.push(...words.slice(i + 1).filter((p) => !/^(<<|<|>|\|)/.test(p)));
      break;
    }
    if (w.startsWith("--")) {
      const name = w.split("=")[0];
      if (name === "--all") all = true;
      else if (name === "--include") include = true;
      else if (LONG_WITH_VALUE.has(name) && !w.includes("=")) i++;
      continue;
    }
    if (w.startsWith("-") && w.length > 1) {
      for (let j = 1; j < w.length; j++) {
        const ch = w[j];
        if (ch === "a") all = true;
        else if (ch === "i") include = true;
        else if (SHORT_WITH_VALUE.has(ch)) {
          if (j === w.length - 1) i++; // value is the next word
          break; // otherwise the rest of the cluster is the value
        }
      }
      continue;
    }
    paths.push(w);
  }
  return { all, include, paths };
}

/** Minimal shell word splitter: handles single/double quotes and backslash escapes. */
function shellWords(s) {
  const out = [];
  let cur = "";
  let quote = null;
  let has = false;
  for (let i = 0; i < s.length; i++) {
    const ch = s[i];
    if (quote) {
      if (ch === quote) quote = null;
      else if (ch === "\\" && quote === '"' && i + 1 < s.length) cur += s[++i];
      else cur += ch;
    } else if (ch === "'" || ch === '"') {
      quote = ch;
      has = true;
    } else if (ch === "\\" && i + 1 < s.length) {
      cur += s[++i];
      has = true;
    } else if (/\s/.test(ch)) {
      if (has || cur) out.push(cur);
      cur = "";
      has = false;
    } else {
      cur += ch;
    }
  }
  if (has || cur) out.push(cur);
  return out;
}

module.exports = { commitScope, parseCommitArgs };
