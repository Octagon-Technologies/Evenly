# Report and block

**Status:** built on `feat/report-block`; server live 2026-12-29, app not released
**Mockup:** https://claude.ai/artifact/UZCoLVFERiCCgJ9Zry39gB (eight screens, approved 2026-12-28 as drawn)

## 1. Behavior brief

**Problem.** People in a group can add names and photos for others to see, and the app had no way to report or hide
them. App Review asks for both (guideline 1.2, and the 2.1 message of 2026-12-28).

**User outcome.** Anyone can report a bill, a photo or a person, and can block a person so that what they add is hidden.

**Non-goals.** A block never removes anyone from a group, changes a balance, or tells the blocked person. Item names,
history lines and people's own names stay visible. The web pages have no report or block.

**Systems.** `supabase/` (table, resolver, two functions), `data/`, `domain/moderation/`, `ui/screen/moderation/`,
`ui/navigation/Moderation.kt`.

## 2. How it behaves

| Where | What |
| --- | --- |
| Bill, ⋯ | Report this bill, Block (or Unblock) whoever added it. Absent on your own bills |
| Photo viewer | Flag button on photos you did not add, receipts and payment screenshots alike |
| Group settings, tap a member | Report, Block, Remove. A name with no account only gets Remove |
| Report form | A reason is required, the note is optional. Send stays live and says "Pick one." |
| After sending | "A person on our team will look at it within 24 hours", and an offer to block |
| Blocked | Their bills read "Hidden bill" with "Show name" in the bills list and on the bill; photos are left out, and the bill says how many |
| Settings, Privacy, Blocked people | The list, with Unblock |

- **Offline:** a report queues in `feedback_outbox` and the sheet says "Report saved", not "sent". A block is a Room
  row, so it applies at once and syncs later.
- **The 24 hours is a promise a person has to keep.** Reports arrive by email at `REPORTS_EMAIL`, default
  `feedback@split-evenly.app`, and are stored in `feedback_tickets` with a snapshot of what was reported.

## 3. Constraints

- **Names are hidden on read, never in storage.** SQL uses `SHOWN_BILL_TITLE` / `SHOWN_GROUP_NAME`; domain bills carry
  `hiddenTitle`. Code that writes or shares a bill's name reads `Expense.realTitle`.
- **`user_blocks` is owner-only** (RLS), with the id fixed to `<owner>__<blocked>`. Unblocking is a soft delete.
- **The app never says who it is reporting.** `resolve_report_subject` looks that up, and refuses non-members.
- **Rollout order:** `supabase/rollouts/20261228_report_block.sql`, then deploy `push-notify` and `feedback`, then the
  app. An app released first fails to sync `user_blocks`, and its reports are refused and dropped.

## 4. Tests

`supabase/tests/report_block.sql`, `iosTest/.../BlockRepositoryTest.kt`, `commonTest/.../FeedbackOutboxTest.kt`,
`UpgradeTest` (Room 41 to 42), `EntitySerializablePartitionTest`. Walked on the iOS simulator 2026-12-28 against a
stand-in server. Android was built, not walked. Live since 2026-12-29; a signed-in report and its email are not yet proven there.
