# Make a group from one-time bills (W11)

**Status:** Phase 1 (data + logic model) drafted 2026-11-26, **waiting for the owner's agreement**. No app
code, no migration applied.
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
  (unticked), *Other bills* (unticked). The bill you came from is always ticked.
- **3.6 Name it** (name + emoji, prefilled from the people) and **Create**.

**Non-goals.**
- No overlap hint (3.2) and no New-sheet entry (3.3).
- No undo / "split the group back into one-time bills" in v1 (§5 Q3).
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
| `groups` (each source quick group) | **Kept, emptied, retired.** New column `merged_into_group_id` = new id, plus `deleted_at`/`deleted_by` stamped. Never hard-deleted. |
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
| `person_links` (per-owner) | Any owner's link naming a loser is rewritten to the survivor. A link that becomes self-to-self is soft-deleted (`deleted_at`). |
| Identity claim in flight | `claim_placeholder` with a retired group id is redirected to `merged_into_group_id` and the remapped user, so a device that queued a claim before the move still lands it. |
| `web_bill_links` | `group_id` → new. Same token, same hash: **every shared link and printed QR keeps working.** |
| `web_sessions` | `group_id` → new, `user_id` remapped. A guest who tapped "That's me" stays signed in as the right name. |
| `resolve_quick_split_by_bill_token` | Only matches `kind='quick'`, so a moved bill's link **stops pulling app users into a group** and becomes claim-only, the normal-group rule (`WEB_CLAIM_SPEC.md` §2.9). See §5 Q4. |
| `group_activity` | New group's row is created by the triggers; old groups get bumped by their `groups` update. |
| `group_passes`, `receipt_scan_log` | Untouched (purchase record and cost ledger). |
| `expense_history` (new rows) | One `moved_to_group` row per moved bill: actor, from group, to group. This is the user-facing record; the Rule-4 audit log is still not built (P0 in `data/AGENTS.md`). |

**Purge safety (load-bearing).** `purge_deleted_groups()` hard-deletes a deleted group's placeholder
`users` by `placeholder_group_id` **and** every object under `receipts/<group_id>/`. A retired quick group
is `deleted_at`-stamped, and the moved receipts' bytes still live under its prefix. So the purge must
**skip any group with `merged_into_group_id` set**, and every placeholder of a source group is re-pointed
(survivors and losers). The purge is unscheduled today, which is the only reason this is not already a
data-loss bug; it lands in the same migration as the RPC.

**Why both `deleted_at` and `merged_into_group_id`.** New clients hide a merged group everywhere, including
Recently deleted, and refuse to restore it. Older clients, which do not know the column, at least stop
showing an empty card on Home (they show it under Recently deleted, where a restore yields an empty
one-time split: harmless, noted in §5).

### 2.2 Who becomes a member, and folding people

The new group's people are the union of everyone on the selected bills, **folded by the same identity
rule as the matcher** (§2.3), computed by the client as an *identity plan* and **re-validated by the
server**:

- An **account** is always itself. Two accounts never fold.
- **Hand-typed names fold into one placeholder** when their normalized names are equal (case and spacing
  ignored, `normalizeName`) or the caller has a `SAME` person link between them, **and** the caller has no
  `NOT_SAME` link between them. The survivor is the oldest placeholder.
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
  they are added and see a history row plus the existing new-group push (§5 Q1 asks the owner to confirm).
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
remaps user ids through a small server-only table, `group_merges (old_group_id, old_user_id, new_user_id,
new_group_id, merged_at)`, RLS on with zero policies (like `web_sessions`). That table is also what makes
the redirected `claim_placeholder` and the idempotent retry possible. It is a trigger, not a policy, for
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
```

An identity key is `u:<accountId>` for an account (or for a placeholder the caller `SAME`-linked to an
account), else `n:<normalizedName>`, split with a suffix where a `NOT_SAME` keeps two equal names apart.
Bills considered: live (`deleted_at` null), `kind='quick'`, not merged, caller is an ACTIVE member, at
least one other person. Settled bills count (§5 Q2).

**Test cases (`commonTest`, `MakeGroupTest`):**

1. Two bills, both "Bob, Tom" typed by hand → SAME; one suggestion.
2. Case and spacing: "bob " and "Bob" → same person.
3. "Bob, Tom" and "Bob, Tom, Henry" → SOME, no Home card, listed in 3.5's middle section.
4. "Bob, Tom" and "Ann" → NONE, listed under Other bills.
5. Account Bob on one bill, typed "Bob" on the other, no link → **different** (no fuzzy account match), SOME.
6. Same, with the caller's `SAME` link → SAME for matching; the plan does **not** fold the name into the
   account.
7. Two typed "Bob"s with the caller's `NOT_SAME` → different people; not folded.
8. A `NOT_SAME` owned by someone else → ignored (only the caller's links count).
9. Two accounts, both named "Bob" → two people, never folded.
10. A bill with only the caller → never suggested, never in a section.
11. Deleted, merged, or normal-group bills → excluded.
12. Three bills with the same people → one suggestion naming 3 bills, not three pairs.
13. Dismissed key → no card; the same people on a 4th bill stays dismissed; adding Henry is a new set.
14. The caller is never in any set, even when typed as a name on someone else's bill (they appear as an
    account).
15. Fold plan: survivor is the oldest placeholder; no two folds target one share (collision → error).
16. `suggestionKey` is independent of bill order and name case.

### 2.6 Where "Not now" lives

**Device-local, in `SecureStorage`** (the existing device KV, already a Koin single), key
`make_group_dismissed`, value the set of `suggestionKey`s. It is a personal UI preference nobody else in
the group needs, so it gets no table, no migration and no sync. The cost: it comes back after a reinstall
or on a second phone. The card is the only thing it hides; 3.4 and 3.5 still work for a dismissed set.
(If the owner wants it to follow the account, a nullable `users.dismissed_group_suggestions` jsonb is the
cheap upgrade.)

---

## 3. Acceptance criteria

- Given two live one-time bills with exactly Bob and Tom, then Home shows the 3.1 card naming both.
- Given I tap "Not now", then the card never returns for Bob and Tom on this device, even after a third bill.
- Given I long-press a one-time bill with Bob and Tom, then the menu offers "Make a group with Bob, Tom".
- Given 3.5, then same-people bills are pre-ticked, partial-overlap bills are unticked in the middle
  section, the rest are under Other bills, and the anchor bill cannot be unticked.
- Given I create "Ski trip" from three bills, then one group holds those bills; every balance, payment,
  receipt and comment is unchanged; Bob and Tom each appear once; the three one-time cards are gone
  from Home and Recently deleted.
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

- **Server first.** `groups.merged_into_group_id text` (nullable) and `group_merges` land before the Room
  column. Old clients omit the column on upsert and keep working (null default).
- **Realtime.** Nothing added to the publication. Proof: `select … from pg_publication_tables` still lists
  only `group_activity`.
- **Soft-delete only.** The RPC issues no `DELETE`. Proof: a grep of its body in the SQL test.
- **Proof of the server half:** `supabase/tests/make_group.sql` (rolls back), covering: money totals per
  person identical before/after; every table's row count by id unchanged; old links resolve via
  `web-claim`'s lookup; a third-party caller is refused; a stale full-row upsert with the old `group_id`
  stays put; a racing second call gets `ALREADY_MOVED`; purge skips a merged group and its receipt prefix;
  `anon` has no EXECUTE.
- **Client:** `MakeGroupTest` (§2.5), a repository test that the push-RPC-pull order holds and that a
  merged group is hidden from Home and Recently deleted, then the iOS sim walk and `ux-firsttimer`.

Slices (each a commit, both targets green):
1. Domain: `MakeGroup.kt` + tests.
2. Server: migration + RPC + guard + purge skip + SQL test, in `schema.sql` only, applied by the owner.
3. Data: Room column, repository call, hide merged groups.
4. UI: 3.4 menu → 3.5 → 3.6 (mock first).
5. UI: 3.1 Home card + "Not now".

---

## 5. Risks and open questions for the owner

1. **Consent.** Other app users on the bills are added without being asked (they can leave). OK, or should
   they get an "Ann put these bills in Ski trip" notice they must accept?
2. **Settled bills.** Count fully settled one-time bills toward the suggestion and list them in 3.5? Proposed: yes.
3. **No undo in v1.** A group made by mistake can be deleted (30-day restore) but the bills don't go back
   to being one-time. OK for v1?
4. **Shared links change role slightly.** After the move, opening a bill's old link in the app no longer
   joins the person to anything automatically; it opens the bill for claiming, like a normal group's link.
   Joining the group needs its invite link. Acceptable, or should moved links keep joining people (to
   the new group)?
5. **Same name, different person.** Two hand-typed "Sam"s who are different people fold into one unless
   the user said "not the same" on the People tab. 3.5/3.6 should show the folded people list so this can
   be caught; is a per-name "these are different" toggle on 3.6 wanted?
6. **Old app versions** see the retired one-time bills under Recently deleted. Harmless, but visible to
   anyone not updated.
