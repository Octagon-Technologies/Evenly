# Combine two people: the same person typed twice

**Status:** built; server change (`20261216_combine_members.sql`) live 2026-12-16; not in a released mobile build
**Mockup:** `design/brainstorm/merge-people.html` (option A, plus the Undo from C)

## 1. Behavior brief

**Problem.** Maya owes you in Lisbon and you owe Maya in Flat bills, as two rows that never cancel out.
The app asks once whether they are the same person; one wrong tap and the question never comes back. And
the same person typed twice in one group could not be fixed at all.

**User outcome.** From a person's page, say who else they are, see the result, and have one person.

**Non-goals.** No long-press selection. No fuzzy name matching. Two people who both have accounts are never
combined. "Is this you?" keeps its own merge, which adds shares together instead of splitting again.

## 2. Rules (owner calls, 2026-12-16)

- The button is **"Same person as someone else?"**, a secondary button directly under Settle up (under
  Record payment when nothing is owed), in any filter. It was at the bottom of the page first, where nobody would look.
- The picker lists, in order: you, people with the **same name**, people in the **same group**, everyone
  else. An earlier "Different people" hides nobody. People left out because both have accounts are named.
- The sheet is **"Finish combining"**, labels the result **"Simplified"**, and the button is **"Combine"**.
- **Different groups:** a private name link. Only you see it, and Unlink on their page takes it back any time.
- **Same group:** a real merge for everyone in that group. **Any member can do it.** It can't be undone once
  the Undo has gone, and it is recorded in the history of the bills it touched.
- **Both on one bill:** the bill is split again between the people now on it. This holds for even and itemized
  bills. Amounts, percentages and share counts typed by hand add up, because there is nothing to re-derive.
  The sheet then names the number of bills instead of promising a total.
- Money already paid above a lowered share becomes extra and pays the next bill (overpayments.md). Payments
  between the two are removed.
- The one kept is the one with an account, else the one whose page it started from. Someone already removed
  from the group is never the one kept.
- **Undo for 3.5 seconds** (Android's `Toast.LENGTH_LONG`), after combining and after "Different people".

| State | Behavior |
| --- | --- |
| Offline, different groups | Works; the link syncs later |
| Offline, same group | Shown combined during the Undo, then put back with "Couldn't combine. Check your connection and try again." |
| Someone else changed one of them first | Nothing is written; "One of them just changed, so try again." |
| App closed during the Undo | Going to the background sends it; being killed writes nothing |
| Old phone pushes the old name back | The server keeps the combined name (`regroup_guard`) |

## 3. How it works

- `domain/people/CombinePeople.kt` decides the sections and what to write (`CombinePlan`): server pairs where
  the two share a group, otherwise one link. `buildPeople(combining = ...)` applies pairs before they land, for
  the preview and during the Undo.
- `data/people/CombineCoordinator.kt` owns the Undo. Links are written at once and removed on Undo; a server
  merge waits for the Undo to pass, because it can't be reversed.
- `combine_members` (SQL) does the merge in one transaction: all pairs or none, safe to repeat.

## 4. Rollout

`supabase/rollouts/20261216_combine_members.sql` is applied to production (migration `combine_members`), checked
by function hash against the tested schema. Builds without this feature are unaffected.

## 5. Proof

| What | Where |
| --- | --- |
| Picker order, plans, linked names, combining with yourself | `CombinePeopleTest` |
| Undo, failure, lost answer, two actions in a row | `CombineCoordinatorTest` (iosTest) |
| Split again, payments, refusals, stale pushes, web guests, claims later | `supabase/tests/combine_members.sql` |
