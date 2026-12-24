---
name: codex-handoff
description: Hand a well-specified Evenly coding task to Codex (the owner's ChatGPT/Codex subscription) in its own worktree, then review, verify and commit it here. Use when the owner says "hand this to Codex", "let Codex build it", "codex handoff", or approves a brief for Codex. Not for small fixes or UI still being designed - those stay in Claude.
---

# Codex handoff

Claude designs, briefs, reviews, verifies and commits. Codex writes the code. The point is to spend the
owner's Codex quota on implementation and keep Claude's usage for design and review.

Script: `.claude/skills/codex-handoff/codex-handoff.sh` (run from anywhere in the repo).
State per task: `.claude/handoffs/<slug>/` (gitignored): brief, prompt, `events-N.jsonl`, `report-N.md`,
`runs.log` (model, effort and reason per run), `session-id`, `base`. Worktree: `.claude/worktrees/codex-<slug>` on branch `codex/<slug>`.

## When to use it

- Yes: a medium feature whose design and data model are already agreed (mockup approved, per
  `AGENTS.md` §7), touching a known set of files.
- No: one-line or few-line fixes, exploratory UI, anything still being decided, schema or RLS changes
  (`supabase/`), release/signing work. Do those here.

## Steps

1. **Brief.** Copy `brief-template.md` to `.claude/handoffs/<slug>-brief.md` and fill every section.
   Codex cannot see this conversation, so paste the decisions themselves, not "as discussed". Name
   every nested `AGENTS.md` for the areas touched: Codex only auto-loads `AGENTS.md` from the repo
   root down to its working folder. Fill `## Codex run` using "Choosing the model" below. Show the owner
   the brief's goal, file list and the model choice with its reason in one short message before launching.

2. **Launch** in the background (Bash `run_in_background: true`; a run takes minutes):
   `.claude/skills/codex-handoff/codex-handoff.sh start <slug> .claude/handoffs/<slug>-brief.md [base-ref]`
   Base defaults to `main`. Tell the owner it is running and in which worktree. Do not poll; you are
   woken when it exits.

3. **Review** when it finishes:
   - Read `report-N.md` and the diff: `git -C .claude/worktrees/codex-<slug> diff $(cat .claude/handoffs/<slug>/base)`
     plus untracked files from `git -C <worktree> status --short`.
   - No hook checks code rules any more, so look for them in the diff yourself: em dashes inside Kotlin
     string literals, and JVM-only APIs (`java.`, `String.format`, `System.`, `synchronized`) in commonMain.
   - Review against the brief's acceptance checks and the nested `AGENTS.md` rules. For a large diff,
     use the review personas in `.claude/agents/` as `AGENTS.md` describes.

4. **Send fixes back** to the same Codex session instead of fixing them yourself, unless the fix is a
   line or two: write numbered notes to a file, then (background)
   `codex-handoff.sh resume <slug> <notes.md>` (same model). Escalate one tier instead when the miss was
   reasoning, not instructions: `resume <slug> <notes.md> <model> <effort> "<why>"`. Repeat step 3. After
   two rounds without convergence, finish it here and tell the owner why.

5. **Verify here.** Codex's sandbox cannot reach the simulator, and its compile claims are not proof.
   From the worktree's `code/`, run the `AGENTS.md` §5 compiles and tests with `--no-daemon` (a daemon
   Codex started inside its sandbox gets reused and can't reach xcrun/simctl or write `~/.android`), then
   launch on the iOS simulator from that worktree, and run `ux-firsttimer` for UI changes.

6. **Commit** in the worktree per `AGENTS.md` §6 (branch `codex/<slug>`, conventional message,
   Claude trailer). The safety hooks (`block-risky-git`, `secret-scan`) apply here, which is why Codex
   must never commit. Name the Codex model and effort used in the commit body.

7. **Clean up** once merged: `git worktree remove .claude/worktrees/codex-<slug>` and delete
   `.claude/handoffs/<slug>/`.

## Choosing the model

Decide the effort from the task, never from habit or the owner's Codex config. The script refuses a brief
without a model, effort and reason, and checks both against `~/.codex/models_cache.json`.

The owner is on a ChatGPT plan with limited Codex usage, so Codex is capped at `gpt-6.2-sol` / `high`.
Claude's review and the simulator check catch what a stronger setting would. There are two settings:

| Task | Pick when the task... | model / effort |
| --- | --- | --- |
| Easier | stays in one layer with an obvious shape, or is a normal feature across a few files: copy or layout tweaks, a composable that mirrors an existing one, tests for existing code, screen + view model + repository call, new navigation | `gpt-6.2-sol` / `medium` |
| Hard | touches money math, split, allocation or balances (`domain/`); sync, merge, outbox or Room migrations (`data/`); auth or sign-in flow; `expect`/`actual` or iOS interop; concurrency; or a refactor across layers | `gpt-6.2-sol` / `high` |

- When a task is partly hard, it is hard. Write the deciding property in `why:`.
- Escalation on resume: medium -> high. If a `high` run still misses on reasoning, finish or fix it here.
- Anything above the cap (`xhigh` or more, or a model other than Sol) only with the owner's explicit yes
  for that task, asked in chat with the reason. Never on your own judgment of risk. After a yes, run with
  `OWNER_APPROVED_MODEL=<model>` set; the script refuses anything over `gpt-6.2-sol` / `high` without it.
- If the cache lists newer models than this table, tell the owner and propose an update rather than
  silently switching.

## Facts the script relies on (codex-cli 0.172.0; re-check after upgrades)

- Sandbox is `workspace-write` with `~/.gradle` and `~/.konan` added per run, so the owner's global
  `~/.codex/config.toml` is untouched. The worktree's git dir is deliberately not writable.
- Every run passes `-m` and `model_reasoning_effort` explicitly from the brief (or the resume args), and
  appends the choice to `.claude/handoffs/<slug>/runs.log`.
- Session id comes from the `thread.started` event in `events-1.jsonl`. These are headless `codex exec`
  runs: they may not show in the Codex desktop app's sidebar; `report-N.md` is the record.
