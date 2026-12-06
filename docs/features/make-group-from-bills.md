# Make a group from one-time bills (W11)

**Status:** Built on `claude/make-group-from-bills-f3f5cd` (slices 1 to 6). Server migration applied to
the live project 2026-11-28 (owner's go-ahead); every screen walked on the iOS simulator against it.
**Owner agent/session:** W11 make-group session (`claude/make-group-from-bills-f3f5cd`)
**Mockup:** `design/brainstorm/home-cards-and-make-group.html` §3, frames 3.1, 3.4, 3.5, 3.6. A faithful
mock of the final screens comes after this model is agreed (AGENTS.md §7).

---

## 1. Behavior brief

**Problem.** Testers keep making one-time splits with the same friends. Each one is its own hidden group
(`groups.kind = 'quick'`, `docs/features/one-time-splits.md`), so the bills never add up into one place
with one balance, and there is no way to turn them into a group afterwards.

**User outcome.** A user with two or more one-time bills involving the same people can turn them into a
named group in three taps. The bills, payments, receipts, comments and people come along, and the money
does not change.

**Entry points (owner-chosen).**
- **3.1 Home card:** shown when 2+ live one-time bills have *exactly* the same people (§2.3). "Not now"
  hides it for that set of people for good (§2.4).
- **3.4 Long-press menu** on a one-time bill: "Make a group with Bob, Tom".
- **3.5 Pick the bills:** three sections, *Same people* (pre-ticked), *Some of the same people*
  (unticked), *Other bills* (unticked). The bill you came from starts ticked and can be unticked like any
other; Next with nothing ticked says "Tick at least one bill."
- **3.6 Name it** (name + emoji, prefilled from the people) and **Create**.
- **Undo for accidents:** inside the new group, above the expenses, "Back to one-time bills" until the
  group is used as a group (§2.7).

**Non-goals.**
- No overlap hint (3.2) and no New-sheet entry (3.3).
- Moving bills between two *normal* groups, or moving a bill into an *existing* group.
- No change to balance math, the split engine, the claim model, or D-02 (no netting).
- Web guests cannot run it, and the web page gets no new UI. Their links keep working (§2.1).

**Platforms and systems affected.** Android + iOS (`domain/`, `data/`, `ui/`), `supabase/` (two columns,
one table, one RPC, one guard trigger, a purge change). `web/` and the `web-claim` function need no code
change; they read `web_bill_links.group_id`, which the RPC rewrites.

---

## 2. The model

### 2.1 What happens to each object

**Decision: re-parent in place into a brand-new group.** Every row keeps its id; only `group_id` (and,
for folded people, a user id) changes. Copying rows to new ids was rejected because it would break every
QR and link already shared (they key on the expense id), detach payments from their shares, and leave two
copies of history.

A new group (fresh id, fresh `invite_token`, `kind = 'group'`, admin = the caller) is created, rather
than promoting one of the quick groups. One code path for every bill, and no bill's hidden quick-group
history (its creator, its created_at) leaks into the new group's identity.

| Object | What happens |
| --- | --- |
| `groups` (new) | Inserted: name, emoji, `base_currency` from 3.6 (default: the caller's), `kind='group'`, `created_by`/`admin_user_id` = caller. |
| `groups` (each source quick group) | **Kept, emptied, retired.** New column `merged_into_group_id` = new id. Not `deleted_at`-stamped, so it never shows in Recently deleted and the 30-day purge never sees it. Never hard-deleted. |
| `expenses` | `group_id` → new. `updated_at` → server now (so `keepNewer` lets the move win on every device). Zone-1 `*_updated_at` and `split_version` untouched: no money changed. |
| `shares` | No `group_id`; only `user_id` remapped for folded people. Ids kept, so allocations stay attached. |
| `expense_items`, `item_claims`, `item_shares`, `bill_participants`, `pending_item_edits`, `web_expense_edits` | `group_id` → new; `user_id` / `claimer` / `proposed_by` columns remapped for folded people. |
| `settlements` | `group_id` → new; `from_user_id`/`to_user_id`/`created_by` remapped. `original_settlement_id` chains kept, so Part B edits still work. |
| `settlement_allocations` | `group_id` → new. `share_id` unchanged. |
| `payment_proofs`, `receipts`, `comments`, `expense_history`, `expense_blocked_users`, `conflicts`, `superseded_split_edits` | `group_id` → new; actor ids remapped. Receipt **bytes stay at `receipts/<old_group_id>/…`**; the row's URL still points there (bucket is public), so nothing is copied. |
| `categories` | A moved bill pointing at a custom category of its quick group: that category row is copied into the new group (new id, same key; a key clash takes a `-2` suffix). Default keys (`"food"`) need nothing. |
| `members` | One ACTIVE row per *person* in the new group (§2.2). Source quick-group `members` rows **stay ACTIVE**. Soft-leaving them would drop the old group from `pull`'s `activeGroupIds`, so no device would ever learn it was retired (same reason as group delete, `supabase/AGENTS.md`). |
| Placeholder `users` (hand-typed names) | Survivor of each fold: `placeholder_group_id` → new. Folded-away losers: `placeholder_group_id` → new as well (see the purge row), plus a LEFT `members` row in the new group with `placeholder_claim_completed_at` + `placeholder_claimed_by = survivor`, the same shape a claimed name has today, so old rows still resolve a name. |
| `placeholder_claim_answers` ("not me") | `group_id` → new, `placeholder_user_id` remapped. A collision on the unique key keeps the existing row and leaves the duplicate behind on the old group (no delete grant exists, by design). |
| `person_links` (per-owner) | **Untouched.** A folded-away name is a LEFT member of the new group, so no reader matches on it any more, and leaving its links as they were is what keeps the undo exact. |
| Identity claim in flight | `claim_placeholder` with a retired group id is redirected to `merged_into_group_id` and the remapped user, so a device that queued a claim before the move still lands it. |
| `web_bill_links` | `group_id` → new. Same token, same hash: **every shared link and printed QR keeps working.** |
| `web_sessions` | `group_id` → new, `user_id` remapped. A guest who tapped "That's me" stays signed in as the right name. |
| `resolve_quick_split_by_bill_token` | **Old links join the new group** (owner call 2026-11-26). It matches `kind='quick'` today; it also matches a bill listed in `group_merge_bills` for its current group, so opening a moved bill's link in the app joins that person to the new group through the ordinary invite path. Links of bills added to the group later stay claim-only, as in any group (`WEB_CLAIM_SPEC.md` §2.9). Consequence: whoever holds a moved bill's link can see every bill in the group. |
| `group_activity` | New group's row is created by the triggers; old groups get bumped by their `groups` update. |
| `group_passes`, `receipt_scan_log` | Untouched (purchase record and cost ledger). |
| `expense_history` (new rows) | One `moved_to_group` row per moved bill: actor, from group, to group. This is the user-facing record; the Rule-4 audit log is still not built (P0 in `data/AGENTS.md`). |

**Purge safety (load-bearing).** `purge_deleted_groups()` hard-deletes a deleted group's placeholder
`users` by `placeholder_group_id` **and** every object under `receipts/<group_id>/`. Two consequences:
every placeholder of a source group is re-pointed to the new group (survivors and losers), and when the
*new* group is later deleted and purged, the purge must also delete the `receipts/<old_group_id>/`
prefixes of the groups merged into it, because the moved bills' photos still live there. Without that,
"gone for good" is false for exactly those photos. The purge is unscheduled today; the change lands in
the same migration as the RPC.

The client hides any group with `merged_into_group_id` set, everywhere. The app has not been
distributed, so there is no older client to account for.

### 2.2 Who becomes a member, and folding people

The new group's people are the union of everyone on the selected bills, **folded by the same identity
rule as the matcher** (§2.3), computed by the client as an *identity plan* and **re-validated by the
server**:

- An **account** is always itself. Two accounts never fold.
- **Hand-typed names fold into one placeholder only when the caller has a `SAME` person link between
  them** (directly or through a chain). That link is written when the name is typed (§2.8), so the decision
  was made by the person who knew. Equal names with no link are **not** assumed to be one person: every
  name the caller types now carries a decision, so an undecided pair was typed by someone else. The
  survivor is the oldest placeholder.
- **A hand-typed name never folds into an account**, even with a `SAME` link. Saying "this name is Bob" on
  Bob's behalf is the claim flow's job (first claim wins, `claim_placeholder`). The name joins the new group
  unclaimed, and Bob gets the existing "Is this you?" card there. The matcher still treats them as the same
  person when deciding what to suggest.

Folding is collision-free by construction: each source bill already had at most one row per person, and
two names being folded always come from *different* bills. The server asserts this and refuses the plan
if two survivors would land on one share (`FOLD_COLLISION`) rather than summing.

### 2.3 The RPC and the guard

```
make_group_from_quick_splits(
  p_group_id text,          -- client-generated, makes a retry idempotent
  p_name text, p_emoji text, p_base_currency text,
  p_source_group_ids text[],
  p_identity_plan jsonb,    -- [{from_user_id, to_user_id}] for folded placeholders only
  p_now bigint)
returns jsonb               -- {ok, group_id} | {ok:false, code, ...}
```

- **`security definer`, granted to `authenticated` only**, with explicit `revoke … from public, anon`
  (Supabase auto-grants `anon` otherwise). Definer is needed: it rewrites rows of several groups, other
  owners' `person_links`, and the RLS-closed `web_bill_links` / `web_sessions`.
- **Who may run it:** an app user who is an **ACTIVE member of every source group**. Hand-typed people
  cannot (no login), web guests cannot (no `auth.uid()`). Other app users on the bills **are not asked**:
  they are added and see a history row plus the existing new-group push (owner call 2026-11-26: no accept step).
- **Checks, inside one transaction:** every source is `kind='quick'`, not deleted, not already merged
  (else `ALREADY_MOVED` with the group it went to, so the app can open it); 1 to 50 sources; the plan only
  folds placeholders that pass §2.2 against the caller's own links; `p_group_id` unused (or already this
  same completed move, which returns `ok`).
- **Locking:** `select … for update` on the source `groups` rows, **ordered by id**, so two people moving
  overlapping bills at once serialize instead of deadlocking. The loser gets `ALREADY_MOVED`. The whole
  move, including the deciding write, happens inside that lock (`supabase/AGENTS.md`: a write that settles
  a race must happen inside the lock that serialises it).
- **Clock:** `p_now` through `_clamp_client_ts()`; the `updated_at` bumps use server time.

**The guard trigger: `group_id` is immutable outside the RPC.** Most synced tables push as full-row
upserts, so a device that edited a moved payment offline would push it back with the *old* `group_id` and
silently pull the row out of the new group. A `BEFORE UPDATE` trigger on every re-parented table resets
`NEW.group_id := OLD.group_id` unless the RPC set a transaction-local flag (`set_config('evenly.regroup',
'1', true)`). A `BEFORE INSERT` arm redirects a row aimed at a merged group to `merged_into_group_id` and
remaps user ids through two small server-only tables, RLS on with zero policies (like `web_sessions`):
`group_merges (new_group_id, old_group_id, old_user_id, new_user_id, merged_at, undone_at)` and
`group_merge_bills (new_group_id, expense_id, old_group_id)`. They are also what make the redirected
`claim_placeholder`, the idempotent retry, old links joining (§2.1) and the undo (§2.7) possible.
It is a trigger, not a policy, for
the same reason `settlement_party_guard` is: a policy would refuse the unchanged rows a device re-sends.
`merge_expense` never writes `group_id` on update, so expenses are safe already; the trigger covers it
anyway.

### 2.4 How other devices see it

No new tables in the publication. The RPC's updates fire the existing statement-level doorbell triggers:
the moved rows ring the **new** group, the `groups` update rings **each old** group, one message per group
per transaction. Each member's device then pulls: step 1 (`members` by `user_id`) finds the new
membership, the new group's pull brings every moved row (same ids, newer `updated_at`, so `keepNewer`
takes them), and the old group's pull brings its `merged_into_group_id`, which hides it. Someone offline
sees it on their next sync. `person_links` rides the 60s tick, as today.

**Not local-first, on purpose.** This is the one write in the feature that needs the network: an atomic
move across several groups cannot be queued as Room writes without exactly the stale-row reversions the
guard exists to stop. The client pushes its dirty rows first, calls the RPC, then runs `syncNow`.
Offline, Create stays live and says on tap that it needs a connection (AGENTS.md §7).

### 2.5 The matching rule (pure `domain/`, new `domain/group/MakeGroup.kt`)

```kotlin
/** One person on one bill, as the matcher sees them. */
data class BillPerson(val groupId: String, val userId: String, val name: String, val isPlaceholder: Boolean)

/** Clusters people across bills into identities, using the People tab's rules (accounts never merge,
 *  nobody is in one group twice, caller's NOT_SAME vetoes, SAME links and equal normalized names join). */
fun personKeys(me: String, people: List<BillPerson>, links: List<NameLink>): Map<Pair<String, String>, String>

/** The other people on a bill, as identity keys, never including [me]. */
fun peopleOf(bill: QuickBill, keys: Map<Pair<String, String>, String>, me: String): Set<String>

enum class Overlap { SAME, SOME, NONE }
fun overlap(a: Set<String>, b: Set<String>): Overlap   // equal and non-empty → SAME; any shared → SOME

/** 3.5's three sections for an anchor bill. */
fun sectionBills(anchor: QuickBill, others: List<QuickBill>, ...): BillSections

/** 3.1: sets of people with 2+ bills, minus dismissed sets, largest first, then newest bill. */
fun groupSuggestions(bills: List<QuickBill>, dismissed: Set<String>, ...): List<GroupSuggestion>

/** The fold plan the RPC re-validates (§2.2). */
fun identityPlan(selected: List<QuickBill>, ...): List<Fold>

/** Stable key for "Not now": the sorted identity keys joined. */
fun suggestionKey(people: Set<String>): String

/** Whether a dismissed set should show again: NEVER never does; NOT_NOW does once a new bill id appears. */
fun isDismissed(key: String, billIds: Set<String>, dismissals: List<SuggestionDismissal>): Boolean

/** §2.8: people to offer while a name is typed, each with their newest bill. */
fun nameSuggestions(typed: String, me: String, people: List<BillPerson>, bills: List<QuickBill>, links: List<NameLink>): List<NameSuggestion>

/** §2.7: no added expense and no payment spanning two moved bills. */
fun canSplitBack(movedBillIds: Set<String>, groupExpenseIds: Set<String>, allocations: List<AllocationRef>): Boolean
```

An identity key is `u:<accountId>` for an account (or for a placeholder the caller `SAME`-linked to an
account), else `p:<oldest placeholder id>` of the caller's `SAME` cluster. Names alone never join two
people (owner call 2026-11-26, §2.8).
Bills considered: live (`deleted_at` null), `kind='quick'`, not merged, caller is an ACTIVE member, at
least one other person. Fully settled bills count (owner call 2026-11-26).

**Test cases (`commonTest`, `MakeGroupTest`):**

1. Two bills, both "Bob, Tom" typed by hand, the second picked from the suggestions (§2.8) → SAME; one
   suggestion.
2. Same two bills, but no links (names typed by someone else) → NONE: equal names alone are not one person.
3. "Bob, Tom" and "Bob, Tom, Henry" → SOME, no Home card, listed in 3.5's middle section.
4. "Bob, Tom" and "Ann" → NONE, listed under Other bills.
5. Account Bob on one bill, typed "Bob" on the other, no link → **different** (no fuzzy account match), SOME.
6. Same, with the caller's `SAME` link → SAME for matching; the plan does **not** fold the name into the
   account.
7. Two typed "Bob"s with the caller's `NOT_SAME` ("Add new person named Bob") → different people; not folded.
8. A `NOT_SAME` owned by someone else → ignored (only the caller's links count).
9. Two accounts, both named "Bob" → two people, never folded.
10. A bill with only the caller → never suggested, never in a section.
11. Deleted, merged, or normal-group bills → excluded.
12. Three bills with the same people → one suggestion naming 3 bills, not three pairs.
13. `NOT_NOW` with bills {A, B} → no card; a new bill C with the same people → card returns (3 bills);
    B deleted and C added → still returns (ids, not a count); `NEVER` → no card after C either; adding
    Henry is a new set.
14. The caller is never in any set, even when typed as a name on someone else's bill (they appear as an
    account).
15. Fold plan: survivor is the oldest placeholder; no two folds target one share (collision → error).
16. `suggestionKey` is independent of bill order and name case.
17. `canSplitBack`: true for a fresh merged group; false after any expense is added (even deleted);
    false after a payment covering two moved bills; still true after a single-bill payment, a comment,
    a rename or a link join.
18. `nameSuggestions("sa")`: one row per person (a `SAME` cluster counts once), prefix match on the
    normalized name, newest last bill first, at most 3, never the caller; each row carries that person's
    newest bill title and date.
19. Choosing "Add new person named Sam" with two Sams suggested writes two `NOT_SAME` links; choosing a
    suggestion writes one `SAME` link and nothing else.


### 2.6 Where "Not now" lives

**Behavior (owner call 2026-11-26).** The card has two ways out besides Create:
- **Not now** hides the card *until the next one-time bill with the same people*. A new matching bill
  brings it back, now counting one more bill.
- **Don't suggest for these people** hides it for that set for good.

Both follow the account: a reinstall or a second phone does not bring the card back.

**Storage: a new synced, owner-scoped table**, shaped like `person_links` and for the same reasons (one
account's private choice, no other member may read it, no `group_id`, so no doorbell trigger and the 60s
tick carries it):

```
group_suggestion_dismissals (
  id text pk, owner_user_id text not null,
  people_key text not null,        -- suggestionKey(): sorted identity keys
  kind text not null check (kind in ('NOT_NOW', 'NEVER')),
  seen_expense_ids text not null,  -- sorted, comma-joined ids of the matching bills when dismissed
  created_at, updated_at bigint not null, row_version bigint not null default 1, deleted_at bigint,
  unique (owner_user_id, people_key)
)
```

RLS `owner_user_id = (select auth.uid())::text` for all, delete revoked. `NOT_NOW` is cleared by the
matcher, not a timer: the card shows again when the set's live bills include an id not in
`seen_expense_ids`. Ids, not a count or a date, so deleting one bill and adding another still counts as
new, and clock skew cannot hide a bill. Dismissing again rewrites the row. Never sent to anyone else.

Two known edges: a dismissal stored by name (`n:sam`) stops matching once Sam claims the name (`u:<id>`),
so the card can return once after a claim; and a `NEVER` is undone only by deleting the row, which no
screen does in v1. 3.4 and 3.5 work for a dismissed set either way.

### 2.7 Back to one-time bills (undo)

**Behavior (owner call 2026-11-26).** Inside a group made this way, a row right above the expenses offers
"Back to one-time bills". It exists for accidents, so it disappears the moment the group is used as a
group, and never comes back:
- any expense is **added** to the group (even if deleted again), or
- a payment is recorded that covers **more than one** of the moved bills (it cannot be split back onto
  one bill without guessing).

Payments on a single moved bill, comments, receipts, claims, a rename and people joining by link do not
lock it. Any ACTIVE app member can use it, the same rule as deleting a group.

**RPC `split_group_back(p_group_id, p_now)`**, definer, `authenticated` only, same locking (sources then
the group, ordered by id). Refuses with `IN_USE` if either lock condition holds, checked under the lock.
Otherwise it reverses the move using `group_merge_bills` and `group_merges`:
- each bill and every row that belongs to it goes back to its own quick group;
- folded people unfold per bill: on a row from source group S, the survivor id maps back to the id that
  came from S (deterministic, because each source had at most one row per person);
- links and web sessions return to their source groups;
- the source groups' `merged_into_group_id` is cleared; the new group gets `split_back_at` (new nullable
  column) and is hidden everywhere, never `deleted_at`-stamped;
- people who joined the new group by link but are on none of its bills keep an ACTIVE row on the hidden
  group (soft, harmless) and see the one-time bills only if they are on them;
- `group_merges.undone_at` is stamped, and each bill gets a `moved_back` history row.

The guard trigger (§2.3) protects both directions.

---

### 2.8 Picking the right Sam when the name is typed (owner call 2026-11-26)

**Mock:** `design/brainstorm/make-group-name-suggest.html`, section "Final". Ideas A-D and 2-5 were not chosen.

On the people step of a **new one-time bill**, typing a name suggests people you have split with before
whose name starts with what you typed. Each row shows the name and, under it, **one chip holding a single
grey line: "from", that person's newest ordinary group as a chip with its emoji**, "⛰️ Chicago with Bae",
because the group is what you remember them by, not a bill in it, **then every other place as an emoji**
(owner call 2026-12-01, `design/brainstorm/same-name-and-known-people.html` 2C). Groups come first, then
one-time bills; a one-time bill has no group, so it shows as its title and date, "Dinner at Nopa · Nov 12"
(`expenseDateChipLabel`: "Dec 30, 2025" in another year; a long title truncates, the date never does).
Tapping the person (not Add) lists every place, one per line; with a single place the tap adds. No
co-people. **Names with the same letters are one row** ("Purity" and "purity"), whoever of them is on the
newest bill (owner call 2026-12-01). A filled tint **Add** pill adds that person. Below the rows, a full-width button
**+ Add new person named "Sam"** (plus sign first) adds someone new. Adding someone new is always a separate, explicit choice.
That button shows only when someone listed has exactly the typed name; while a name is half typed, the
field's own Add adds it as typed. With an exact match, Return, the field's Add and Next all keep the name
and say "Pick Sam below, or add a new person." (built 2026-11-26, iOS sim checked).

What each choice writes, all local-first and synced as today:
- **Add (existing Sam):** the bill still gets its own placeholder (names are group-scoped), plus one
  `person_links` row `SAME` (owner = me, `user_id` = the new placeholder, `person_id` = the chosen one).
- **Add new person:** the placeholder, plus one `NOT_SAME` link to each Sam that was suggested, so they are
  never folded and never suggested as the same.
- No suggestion shown (a name you've never typed): just the placeholder, as today.

These are the People tab's own links, so its pages agree with the grouping for free. Suggestions come
from names in any of my groups and one-time bills (including names someone else typed, which picking
then links), up to 3, one per name, newest first. Accounts are not suggested here in v1: adding an
account to a one-time bill without an invite is a separate decision. Normal groups' pickers are unchanged
(they already list the group's own people).

## 3. Acceptance criteria

- Given two live one-time bills with exactly Bob and Tom, then Home shows the 3.1 card naming both.
- Given I tap "Not now", then the card stays hidden on every device I sign in on, until a new one-time
  bill with Bob and Tom appears, and then it returns.
- Given I tap "Don't suggest for these people", then it never returns for Bob and Tom.
- Given I just made "Ski trip" by accident, when I tap "Back to one-time bills", then the bills are
  one-time bills again with their payments and names exactly as before, and "Ski trip" is gone.
- Given anyone added an expense to "Ski trip", then "Back to one-time bills" is gone for good.
- Given Henry opens an old link to one of the moved bills in the app, then he joins "Ski trip".
- Given I long-press a one-time bill with Bob and Tom, then the menu offers "Make a group with Bob, Tom".
- Given 3.5, then same-people bills are pre-ticked, partial-overlap bills are unticked in the middle
  section, the rest are under Other bills, and the anchor bill cannot be unticked.
- Given I create "Ski trip" from three bills, then one group holds those bills; every balance, payment,
  receipt and comment is unchanged; Bob and Tom each appear once; the three one-time cards are gone
  from Home and never appear in Recently deleted.
- Given Bob had opened a bill's link before, then the same link and QR still open his bill and his name.
- Given Tom has an account and is offline, then on his next sync he is in "Ski trip" and the old cards are gone.
- Given Tom edited a moved payment offline, then after he syncs the payment is still in "Ski trip".
- Given Ann and I both make a group from the same bill at once, then exactly one group gets it and the
  other sees "Already moved" with a way to open it.
- Given I am offline, then Create stays tappable and tells me it needs a connection.

| State | Expected behavior |
| --- | --- |
| Empty | Fewer than 2 bills share people: no card. 3.4 still works from 1 bill (the group is then just that bill). |
| Loading | 3.5 waits for the hydrated pull (`HydrationTracker`), never claims "no other bills" early. |
| Error | RPC refused: 3.6 stays open with the reason; nothing local changed. |
| Offline | As above; nothing queued. |
| Permission | Not a member of one picked bill (removed meanwhile): `NOT_MEMBER`, list refreshes. |
| Stale local | Guard trigger keeps moved rows in the new group; `group_merges` redirects inserts. |

---

## 4. Constraints, tests, slices

- **Server first.** `groups.merged_into_group_id` and `groups.split_back_at` (nullable), the server-only
  `group_merges` / `group_merge_bills`, and the synced `group_suggestion_dismissals` land before their
  Room counterparts. The new synced table joins `SYNCED_TABLES`, the sign-out wipe and
  `EntitySerializablePartitionTest` like `person_links`.
- **Realtime.** Nothing added to the publication. Proof: `select … from pg_publication_tables` still lists
  only `group_activity`.
- **Soft-delete only.** The RPC issues no `DELETE`. Proof: a grep of its body in the SQL test.
- **Proof of the server half:** `supabase/tests/make_group.sql` (rolls back), covering: money totals per
  person identical before/after; every table's row count by id unchanged; old links resolve via
  `web-claim`'s lookup; a third-party caller is refused; a stale full-row upsert with the old `group_id`
  stays put; a racing second call gets `ALREADY_MOVED`; purge skips a merged group and its receipt prefix;
  `anon` has no EXECUTE; `split_group_back` restores every row and id exactly and refuses with `IN_USE`
  after an added expense or a two-bill payment; a moved bill's link resolves to the new group; purging the
  new group also clears the old receipt prefixes.
- **Client:** `MakeGroupTest` (§2.5), a repository test that the push-RPC-pull order holds and that a
  merged group is hidden from Home and Recently deleted, then the iOS sim walk and `ux-firsttimer`.

Slices (each a commit, both targets green):
1. Domain: `MakeGroup.kt` + tests.
1b. Data + UI: name suggestions on the one-time people step (§2.8). First, because the grouping only
    recognises people through the links it writes.
2. Server: migration + RPC + guard + purge skip + SQL test, in `schema.sql` only, applied by the owner.
3. Data: Room column, repository call, hide merged groups.
4. UI: 3.4 menu → 3.5 → 3.6 (mock first).
5. Server + UI: "Back to one-time bills".
6. UI: 3.1 Home card, "Not now" and "Don't suggest" (dismissal table synced).

---

## 5. Decisions and what is still open

Owner calls, 2026-11-26: no accept step for other app users; fully settled bills count; undo via "Back to
one-time bills" until the group is used (§2.7); old links join the new group (§2.1); "Not now" lasts until
the next matching bill and follows the account, with a separate "Don't suggest" (§2.6); no older app
versions to support.

Same-name people: settled by asking when the name is typed (§2.8). Row layout chosen: the "Final"
section of `design/brainstorm/make-group-name-suggest.html`.

Still open:
1. **Old links now open the whole group.** A friend who only had the link to one dinner can see every
   bill in the group once they join. This follows from the decision above; flagged so it is a known choice.

---

## 7. Completion report (2026-11-26)

**Commits** on `claude/make-group-from-bills-f3f5cd`: `523d9ef` matching logic, `a3005b7` name suggestions,
`233f126` server, `f68bed5` data layer, `fe784df` screens, Home card and undo.

**Verification actually run**
- `compileAndroidMain`, `compileKotlinIosSimulatorArm64`, `testAndroidHostTest`, `iosSimulatorArm64Test`,
  `androidApp:assembleDebug`, `linkReleaseFrameworkIosArm64`: green. `MakeGroupTest` 20/20, `MakeGroupRepositoryTest` 6/6,
  `MakeGroupLabelsTest` 2/2.
- SQL: on a local Postgres 16 with Supabase stubs, `make_group.sql` (move, refusals, money unchanged,
  stale pushes, old link, undo) and the existing `payment_edits`, `web_group_page`, `payment_proofs` pass.
  The migration alone (the changed functions plus the W11 section of `schema.sql`) was applied to a copy
  of the pre-change schema, passed the same four tests, and re-applied cleanly.
- Live project (2026-11-28): migration applied as `w11_make_group_from_one_time_bills` after checking the
  four replaced functions differed from live only in comments; `make_group.sql` passes on live (rolls
  back); security advisors show no new finding beyond the deliberate patterns (server-only tables with no
  policies, signed-in-only definer RPCs).
- iOS simulator against live, as the debug account: long-press "Make a group with Ann, Ben, Dan" (3.4),
  pick screen and its "Tick at least one bill." hint (3.5), name screen and Create (3.6) for one bill and
  for two bills; the two-bill group showed 4 members (names folded) and $22.00 each on Balances
  ($10 + $12); "Back to one-time bills" restored both cards; the Home card (3.1) appeared for two bills with
  the same people, pre-ticked both, and "Not now" hid it and synced (`NOT_NOW`, 2 bills).
- `ux-firsttimer` (Priya, organiser): no P0/P1. P2: a brief blank page while navigating into the new
  group; "Not now" gives no confirmation, the card just goes.

**Not verified**
- The two-device case (another member's phone picking up the move) is covered only by the SQL test.
- Android was not run on an emulator (iOS is the default check, AGENTS.md §5); it builds and its tests pass.

**Discovered, out of scope**
- `GroupExpensesTab.kt` (710 lines) is over the 600-line ceiling and not in the quarantine table; this
  change added one parameter.
- A guest who claims a name in the new group after a move, from a bill that is then moved back, keeps a
  session on the hidden group and has to tap their name again.
