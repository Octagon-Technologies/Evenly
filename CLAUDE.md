@AGENTS.md

## Claude Code specifics

The briefing above is the shared, cross-tool one (`AGENTS.md`, also read by Codex, Cursor, Copilot and
others). These notes apply only to Claude Code.

- **Nested briefings load on demand.** Every directory in the §2 table has a `CLAUDE.md` containing
  `@AGENTS.md`, so that area's rules enter context when you read a file there. Nested files are **not**
  re-injected after `/compact` — if a long session drifts on an area rule, re-read that directory's
  `AGENTS.md` rather than assuming it is still in context.
- **`.claude/rules/kmp-source-sets.md`** covers the gap nesting cannot: it fires on `androidMain` and
  `iosMain` paths and points at the owning layer's briefing.
- **Hooks in `.claude/settings.json`** are safety-only: `block-risky-git` (`--no-verify`/`--no-gpg-sign`/
  force-push to main) and `secret-scan` run on `git` commands. The owner removed the code-quality hooks
  (em-dash, KMP footgun, lint, schema-before-entity) on 2026-12-22, so those rules are now yours to check
  by hand: no em dashes in Compose strings, no JVM-only APIs in commonMain, schema before entity.
- **Skills:** run `ux-firsttimer` before finishing any UI change (build-time mode), not only when asked to
  audit. `kmp-parity-review` walks a commonMain diff for cross-target compile/behavior parity — run it
  alongside `ux-firsttimer` gating, or before committing any `expect`/`actual` change. `android-cli` handles
  Android SDK and emulator chores. `codex-handoff` sends an agreed, medium-sized feature to Codex in its own
  worktree, with the Codex model and effort chosen from the task's risk; Claude still reviews, verifies on the
  simulator and commits.
- **Six review personas** in `.claude/agents/` (`spec-conformance`, `functional-correctness`,
  `idiom-standards`, `edge-cases`, `system-design`, `security-data-safety`) decompose "is this correct" per
  AI_WORKFLOW_PLAYBOOK.md §4 — opt-in via the `Agent` tool or a `Workflow`, not automatic on every diff.
- **Do not spawn an `Explore` or general-purpose agent for a lookup you can grep** — see §3. Reserve
  subagents for genuinely open-ended, cross-cutting questions.
