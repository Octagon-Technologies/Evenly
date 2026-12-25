# Evenly · December 21 release feedback

Implementation queue for the owner’s Android recordings, screenshots and web feedback. Each numbered document is a ready-to-run prompt for a separate Codex session. The common instructions below apply to every prompt.

Planning snapshot: local `main` and the current branch were both at `4ef9d71`, 20 commits behind published `origin/main` at `43f18e0`. The first four sessions must use published `origin/main` (or a newer approved main commit) as their common base. Resolve the latest upstream main when starting or integrating each session.

## Start these sessions

| Session | Priority | Prompt | Start now? |
| --- | --- | --- | --- |
| 01 | P0 | [Group joining, live roster and duplicate names](01-group-joining-and-roster.md) | Yes |
| 02 | P0 | [Authentication, OTP and the Home handoff](02-auth-and-loading.md) | Yes |
| 03 | P1 | [Group emoji picker and LRU](03-emoji-picker.md) | Yes |
| 04 | P1 | [Mobile participants, category picker and currency layout](04-mobile-expense-editor.md) | Yes |
| 05 | P1 | [Receipt processing experience](05-receipt-processing.md) | Design and diagnosis now; integrate after 04 |
| 06 | P0 | [Resolve invalid servings after quantity changes](06-serving-reconciliation.md) | Design/diagnosis now; implement shared portions after 01 and 04 |
| 07 | P1 | [Web bill editing, missing items and change history](07-web-bill-editing.md) | Design/diagnosis now; implementation after 06 |
| 08 | P1 | [Web page headers, identity and results](08-web-identity-and-results.md) | Research and three mockups now; implementation after 07 |
| 09 | Design decision | [Simplify finishing assignments](09-finish-assignments.md) | Separate mockup session now; implementation after 06 and owner decision |

Recommended first four active implementation sessions are 01 through 04. The remaining sessions can do independent design work while those run. Prioritize 06 immediately after the shared group and editor dependencies are ready.

## Common prompt instructions

- Work from the latest published `origin/main` in your own Codex-linked Git worktree and dedicated `codex/dec21-<slug>` branch. Read root `AGENTS.md`, nearest layer instructions, relevant feature briefs and design references. Resolve the current upstream main hash before creating the branch. If you already have an isolated worktree, reuse it. The original checkout had unrelated PersonScreen changes and untracked testing screenshots during planning. Leave them alone.
- Begin with a read-only scout and a feature brief using `docs/features/_TEMPLATE.md`. Check the current implementation against the evidence and update the brief with confirmed causes and acceptance criteria. Use the actual names and paths in the prompt as starting points; verify them against current main.
- For new screens or non-trivial visual changes, show the owner faithful mockups first and get their design decision before implementing that UI. Reuse Evenly’s actual tokens and components. Walk the changed flow using `.claude/skills/ux-firsttimer/SKILL.md` and clear P0/P1 issues before review.
- Keep changes within the prompt's ownership boundaries. In shared files, touch only the named functions/sections. Coordinate proposed shared API, migration and navigation changes through the integration queue. Keep per-feature changes and selective commits.
- For app changes, follow root verification requirements from `code/`: compile Android and iOS simulator targets, run both platform test suites, build the Android debug app as appropriate, and launch a simulator for manual verification. For Android-specific OTP, also verify on Android. For web changes, run `npm test`, `npm run typecheck`, and `npm run build` in `web/`, then walk the mock/real test routes on a phone-sized viewport. For server changes, prove against local SQL/RLS and exercise both clients, with forward and rollback SQL and compatible older clients. No production apply/deploy without owner approval.
- Attach the feature checkout/PR if the desktop supports it. Report reproduction, measured before/after where relevant, test output, screenshots or video, commit hash, and any rollout dependencies. Commit only after green checks, per AGENTS.md. Keep each branch ready for the owner's review; approval happens sequentially as described below.

## Checkpoint and merge workflow

The owner should always be able to open a build of the latest approved `main`.

1. Use a clean dedicated integration checkout of `main`. Keep private worktree/test state out of it. One session (the integration session or current approved feature session) owns this checkout and the final merge queue.
2. Review the feature's mockups and branch build first. Once the owner approves that implementation, update the branch with the latest `main`, resolve conflicts with the feature owner, and rerun affected checks on the integrated commit. If the update materially changes the reviewed behavior, show that change for review.
3. Merge only the approved, verified feature into `main` through its PR or the repo's established merge workflow. Record the resulting main commit and any server/site rollout needed for the feature to work. Never merge the next pending feature simply because it is ready.
4. Build and launch from the integration checkout at that exact main commit, leaving the relevant simulator running for the owner. For web work, serve the integrated main bundle locally and inspect the phone layout. A separate explicit rollout approval is required for hosted DB functions, migrations and website deployment. Where rollout is required for review, present the ordered rollout and test evidence before requesting it.
5. Once the current change is verified on main, advance to the next approved feature. Rebase remaining implementation branches on this updated main when needed. Keep only one manual simulator review active at a time, so two sessions cannot replace each other's running app.

Prefer this merge order when approvals are available: **01 → 02 → 03 → 04 → 06 → 05 → 07 → 08 → 09**. Sessions with independent file ownership can land earlier when ready and approved. Hard dependencies still apply. The release device-optimized iOS framework link, Android release build and cumulative cross-device smoke tests belong on final integrated main ahead of publishing. Publishing is a separate owner decision.

### Shared files and boundaries

| Shared area | Ownership and coordination |
| --- | --- |
| `data/remote/supabase/HydrationTracker.kt`, `SyncEngine.kt`, `SyncManager.kt` | 01 owns changes to the join/roster sync and transport. 02 owns Home/auth rendering and timing. If auth requires a shared sync change, coordinate it with 01 and use its merged API. |
| `ui/navigation/WiredScreens.kt`, `EvenlyNavHost.kt` | 02 owns auth/Home gate; 03 owns NewGroup emoji-related section; other sessions edit only their own routes/callbacks. |
| `supabase/schema.sql`, `supabase/functions/web-claim/index.ts` | 01 group member/preview and duplicate protection first; 06 quantity/assignment consistency second; 07 web line additions and expense edit APIs third. Distinct rollouts and tests; rebase before implementation touching the same RPC. |
| `AddExpenseScreen.kt`, `AddExpenseSheets.kt`, `BillEditScreen.kt`, `ItemizedExpenseBody.kt` | 04 owns participant selection, category and field layout. 05 owns receipt processing state and its wiring. 06 owns quantity-change semantics and assignment repair. Start 05/06 with models or mocks and integrate editor changes after 04. Coordinate any overlapping changes between 05 and 06. |
| `BillServingsSheet.kt` and assignment routes/cards | 04 owns display sizing only; 06 owns serving conflict recovery; 09 owns the Finish navigation and completion UX after 06. |
| `web/src/screens/ClaimList.svelte`, `group/ExpenseSheet.svelte`, claim store | 06 owns the serving-conflict behavior; 07 owns edit and missing item/history flows; 08 owns presentation, top bar and identity switch only. Apply in that order. |

## Evidence index

All files are in `/Users/DaChelimo/Downloads/` on this machine. Times below are approximate elapsed recording times based on sampled frames. Screenshots are from the owner's request. Do not add the recordings or any visible sign-in credentials to Git, or reproduce private invite tokens or addresses in mockups.

| Reference | Relevant moment |
| --- | --- |
| [Recording A](</Users/DaChelimo/Downloads/screen-20261221-123127-1797845342142.mp4>) (2:25) | ~0:00–0:38 auth/debug email, blank Home shell; ~0:48–1:06 emoji picker; ~1:18–1:40 expense entry; ~1:45–2:22 participant dialog and one-time names |
| [Recording B](</Users/DaChelimo/Downloads/screen-20261221-123752-1797845542501.mp4>) (5:30) | ~0:05–0:27 receipt processing; ~0:30–1:10 cramped KES fields and servings; ~1:17 review assignments; ~1:55–2:30 reduced quantity/invalid assignments; ~3:25–4:15 web claim and add missing Chips; ~4:18 results; ~4:40–4:57 web expense editor/category; final seconds mobile history |
| [Recording C](</Users/DaChelimo/Downloads/screen-20261221-130557-1797847511664.mp4>) (0:46) | First ~13 s stuck Joining; ~0:16 web roster already includes others and duplicate Steve; ~0:22 onward mobile only shows the joiner while web later shows the extra joined person |
| [Animation inspiration](</Users/DaChelimo/Downloads/VID_20261221_015020_541.mp4>) (0:25) | ~0:03–0:05 email-to-code transition; ~0:08–0:11 and ~0:16–0:19 animated verification loop; ~0:12 error recovery; ~0:20 success. Adapt motion to Evenly’s own visual identity. |
| [Screenshot 123300](</Users/DaChelimo/Downloads/Screenshot_20261221-123300.png>) | KES each/total inputs visibly clipped |
| [Screenshot 123442](</Users/DaChelimo/Downloads/Screenshot_20261221-123442.png>) | Too many servings assigned with a confusing repair action |
| [Screenshot 123640](</Users/DaChelimo/Downloads/Screenshot_20261221-123640.png>) | Oversized web results amount and Edit claims placement |
| [Screenshot 123658](</Users/DaChelimo/Downloads/Screenshot_20261221-123658.png>) | Low-visibility Viewing as switcher, outline Edit expense and large dock total |
| [Screenshot 130429](</Users/DaChelimo/Downloads/Screenshot_20261221-130429.png>) | Mobile invite with no member preview |

## Design choices awaiting owner approval

01: invite preview/claim-name interaction (including selecting an existing name or joining as someone new). 02: email transition and progress states. 03: emoji control and category-chip alternatives. 04: batch-add sheet, one-time names, category list and KES layout. 05: centered receipt-processing card and motion. 06: repair experience for removed assigned servings. 07: edit/missing-item and visible change card. 08: three identity-header directions and results adjustments. 09: simplified Finish flow with unassigned-item handoff. Each session should bring these decisions in its own review.

