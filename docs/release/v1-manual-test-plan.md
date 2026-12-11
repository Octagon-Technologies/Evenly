# Evenly v1: manual release test plan

**Purpose:** decide, with evidence, whether what is merged today is v1. Not a feature wishlist.
**Time:** about 4 hours for the first full pass with two phones and a laptop; 15 minutes for the smoke
run after each fix.
**Written:** 2026-11-30, against `fix/overnight-review`. Every feature branch
on the briefs index is merged except `docs/w9-claim-your-books` (docs only).

---

## 0. Where to stop: the release rule

You are not choosing between "ship" and "one more feature". You are choosing a **freeze line**, then
letting this plan decide when the frozen app is good enough.

1. **Freeze now.** v1 is what is in the app today. Anything not yet built (unified balances and "Are these
   you?", the rest of the Nov tester round W1 to W9, recurring expenses, App Overview items that were never
   built) is v1.1. New ideas go on a list, not a branch.
2. **Only bugs found by this plan get fixed before release.** A fix is a fix, not a redesign.
3. **Every exposed feature either passes or is hidden.** Half-working is worse than absent. Hiding is a
   valid fix (the way `DARK_MODE_ENABLED = false` already is).
4. **Ship when:** zero S1 open, every S2 has a workaround you would be fine explaining in a support reply,
   and the smoke run (§6) passes on release builds of both platforms on the same day.

**Severity**

| Level | Meaning | Examples | Release? |
| --- | --- | --- | --- |
| S1 | Wrong money, lost data, crash or dead end in a core flow, cannot sign in or join | Shares do not sum to the total; an edit vanishes after sync; joining by link fails | Blocks |
| S2 | Works, but a normal person would get stuck or confused, and recovery exists | Unclear button, missing feedback after save, slow sync (> 30 s) | Fix if cheap, else note |
| S3 | Cosmetic | Alignment, copy polish, an icon | v1.1 list |

**The core flows** (S1 if any of these breaks): sign in, create group, invite and join, add expense
(every split mode), itemized bill + claim, balances, settle up, sync between two devices.

---

## 1. Why this plan is cheap

Instead of one test per feature, the plan runs **seven connected stories**. Each story leaves data the next
one uses, so you never set up twice, and every screen you open is also checked against the same handful of
**invariants**. One pass of the stories touches every exposed screen at least once and the core ones
several times, from three different viewers.

### The invariants (check at every ✅ checkpoint, takes about 30 seconds)

- **I1 Sums:** every expense's shares add up to its total to the cent, including itemized bills with tax
  and tip.
- **I2 Three-way agreement:** the same figure is identical on Ava's iPhone, Ben's Android, and the web
  page. Different numbers on two surfaces is always S1.
- **I3 Balance equals settle:** a balance row's amount equals what its Settle screen asks for.
- **I4 Nothing silent:** every tap either does something visible or says what is missing.
- **I5 Survives a kill:** force-quit and reopen; the screen comes back with the same data.

---

## 2. Setup (once, about 30 minutes)

### Preflight (an agent can do these; ask for them before you start)

- [ ] Both platforms green: `compileAndroidMain`, `compileKotlinIosSimulatorArm64`,
      `linkReleaseFrameworkIosArm64`, both test suites (AGENTS.md §5).
- [ ] `fix/overnight-review` merged to `main`; the build you test is built from `main`.
- [ ] `USE_LOCAL_WEB_CLAIM_HOST` is `false` in `WebBillLink.kt`; split-evenly.app serves the current web
      bundle; deployed edge functions match the repo; every migration in `supabase/` is applied.
- [ ] Supabase security advisors show no RLS errors.
- [ ] Crash reporting and analytics receive events from a release build.

### Builds: release builds on real phones

Test **release** builds, not debug and not the simulator. Push, camera, payment-app deep links, R8
minification on Android, and the iOS release link only show their bugs on real release builds.

| Who | Device | Build | Sign-in method | Plays |
| --- | --- | --- | --- | --- |
| **Ava** (you) | iPhone | TestFlight | Sign in with Apple | Group creator, payer |
| **Ben** | Android phone | Release APK (minified) | Sign in with Google | Member with the app |
| **Cam** | Laptop browser, private window, and later your phone's browser | split-evenly.app | none | Friend who will not install |
| **Dana** | nobody | n/a | n/a | Placeholder name that is never claimed |

Use **fresh accounts** you can throw away (the app writes to production). Ben needs a Venmo or Cash App
installed (no money is moved; you only check the hand-off opens pre-filled).

### Test data (amounts chosen so the math is checkable by hand)

Write the actual results next to the expected ones as you go; the "who got the extra cent" answer is
carried forward.

---

## 3. The stories

Each step is **do → expect**. ✅ means "check all five invariants here".

### Story 1: First launch and identity (both phones, 20 min)

| # | Do | Expect |
| --- | --- | --- |
| 1.1 | Fresh install on both phones, open | Splash in brand blue, no white or black flicker; Welcome carousel shows once |
| 1.2 | Ava: Sign in with Apple. Ben: Sign in with Google | Lands in onboarding, not an error or a blank screen |
| 1.3 | Onboarding: enter name; Ava adds a Venmo handle, Ben adds a Cash App handle (Settings → Payment apps if onboarding skips it) | Saved; visible again after relaunch |
| 1.4 | Force-quit, reopen | Still signed in, Home shows the empty state with a clear first action |
| 1.5 | Ben: sign out, then sign in with the **email magic link** instead | Email arrives within a minute; link opens the app and signs in; Ben's name and handle are still there |
| 1.6 | Ava: airplane mode on, open the app, then off | App opens offline without a dead end; recovers when online |

### Story 2: The trip group, the core loop (all three, 60 min)

**Setup.** Ava creates group "V1 Test Trip" with an emoji, currency USD.

| # | Do | Expect |
| --- | --- | --- |
| 2.1 | Ava: invite. Use **Copy link** once and the share sheet once; also show the QR | Link and QR both present; share sheet opens |
| 2.2 | Ben: open the link on Android | App opens the join sheet (not the browser, not Play Store); join succeeds; group appears on Home |
| 2.3 | Cam: open the same link in the laptop browser | Web group page loads with no account; Cam can pick or enter a name |
| 2.4 | Ava: add member "Dana" by name only | Dana appears as a member without an account |
| 2.5 | Ava adds **E1 Hotel $120.00**, paid by Ava, **Even** across Ava, Ben, Cam, Dana | $30.00 each ✅ |
| 2.6 | Ben adds **E2 Gas $60.00**, paid by Ben, **By share** Ava 2, Ben 1 | Ava $40.00, Ben $20.00; appears on Ava's phone without a manual refresh ✅ |
| 2.7 | Ava adds **E3 Groceries $100.00**, paid by Ava, **Even** across Ava, Ben, Cam | 33.33 / 33.33 / 33.34. **Write down who got 33.34**; it must be the same person on all three surfaces ✅ |
| 2.8 | Ava adds **E4 Tickets $50.00**, paid by Ava, **Percentage** Ben 60, Cam 40 (Ava not on it) | Ben $30.00, Cam $20.00; Ava owes nothing on it |
| 2.9 | Ava adds **E5 Taxi $47.10**, paid by **Cam**, **Exact**: first type Ava 20.00, Ben 27.00 and tap Save | Save stays live and says 10¢ is unassigned (I4). Fix Ben to 27.10, save ✅ |
| 2.10 | On E3: set a date three days ago, a category, and attach a receipt photo from the camera | Expense moves under the right day header; receipt opens full screen; survives relaunch |
| 2.11 | **Balances tab, Ava's phone** | Owes you: Ben $93.33 or $93.34, Cam $83.33 or $83.34, Dana $30.00. You owe: Ben $40.00, Cam $20.00. **Not netted** into one row ✅ |
| 2.12 | **Balances tab, Ben's phone** and **web group page as Cam** | Same pair figures as 2.11 from their side (Ben owes Ava 93.3x, Ava owes Ben 40.00, Ben owes Cam 27.10) ✅ |
| 2.13 | Tap each balance row → Settle | Settle screen asks for exactly the row's amount (I3) |
| 2.14 | Ben: edit **E1** to $160.00 | Shares become $40.00 each; Ava sees it within ~10 s; expense History shows the edit with who and when |
| 2.15 | Ava: comment on E1; Ben replies | Both see the thread; unread marker clears after viewing |
| 2.16 | Ava: delete E4 → Home → Recently deleted → restore | E4 returns with the same split; balances match 2.11 again (with E1 at $160) ✅ |
| 2.17 | Expenses tab: search "taxi", filter by member Cam, open Overview tab | Search finds E5; filter shows only Cam's; Overview totals equal the sum of live expenses |

### Story 3: Restaurant bill, itemized (all three, 40 min)

The signature flow. Use a real restaurant receipt if you have one; otherwise type these items.

**Receipt:** Margherita 18.00, Pepperoni 20.00, Salad 12.00, Drinks 10.00 (shared). Subtotal 60.00,
tax 6.00, tip 12.00, total **78.00**.
**Expected totals** (extras spread in proportion, factor 1.3): Ava 23.40, Ben 32.50, Cam 22.10. Sum 78.00.

| # | Do | Expect |
| --- | --- | --- |
| 3.1 | Ava: add expense, **By items**, **scan** the receipt | Items pre-filled and editable; any wrong line can be fixed in place; a low-confidence scan says so instead of guessing silently |
| 3.2 | Add tax and tip as extras, save | Bill total 78.00; "How should everyone pick their items?" appears |
| 3.3 | Choose **Everyone picks their own** → **Share this bill** / **Share link or QR code** | Link and QR shown |
| 3.4 | Ben: open the link on Android, take Pepperoni and one Drinks serving | Claim saved; Ava's progress screen updates |
| 3.5 | Cam: scan the QR with a phone camera (browser, no app), take Salad and one Drinks serving | Web claim works with no account; Ava sees it |
| 3.6 | Ava: take Margherita on her phone | All items claimed; review shows 23.40 / 32.50 / 22.10 ✅ |
| 3.7 | Ava: edit the bill (change Salad to 14.00) after claims | Claims kept; Cam's total updates; Cam's web page shows the new figure on reload ✅ |
| 3.8 | Second bill, **Assign on this phone**: Ava assigns every item herself, leaves one unassigned, backs out | Bill shows as unfinished on Group home with a way back in (no lost work); finish it |

### Story 4: Settling up (all three, 30 min)

| # | Do | Expect |
| --- | --- | --- |
| 4.1 | Ben: open E3, pay back **only that expense** (his 33.3x) via Ava's Venmo | Venmo opens with amount and Ava's handle pre-filled. Cancel in Venmo, return, confirm "paid" |
| 4.2 | Ben: attach a payment screenshot | Uploads with visible progress; Ava sees the proof on the payment |
| 4.3 | Check E3 and balances | Ben's E3 remaining is 0; the original share still shown smaller; Ben owes Ava drops by exactly that ✅ |
| 4.4 | Ben: **partial** payment of $10.00 against E1 | E1 remaining for Ben = 30.00 (40 − 10) ✅ |
| 4.5 | Ava: from Balances, pay Ben the full $40.00 she owes | "You owe Ben" disappears; E2 moves to Settled once every share is paid |
| 4.6 | Ava: on the "Owes you" row for Dana, record "**Dana paid you**" $30.00 | Works even though Dana has no account; Dana's row clears |
| 4.7 | Ava: open the payment in **Payments**, tap Change, edit $40 → $35, then back | Balances follow the edit both times; Ben's phone agrees ✅ |
| 4.8 | Cam: on the web bill from Story 3, pay back | Web records it; Ava's phone shows it |
| 4.9 | **People tab** on Ava's phone → Ben | Per-person totals across groups, two-sided, not netted; record a payment here and see it allocated oldest-first ✅ |

### Story 5: One-time bills and making a group (Ava + Cam, 20 min)

| # | Do | Expect |
| --- | --- | --- |
| 5.1 | Ava: **Split a one-time bill**, $45.00 Coffee, names Sam and Lee | $15.00 each; no group screen is shown; a bill card appears on Home |
| 5.2 | Share the link; Cam opens it as "Sam" and pays back on the web | Ava sees Sam paid |
| 5.3 | Second one-time bill $30.00 Lunch, Ava and Sam | $15.00 each |
| 5.4 | Home card → **make a group** from both bills | New group holds both bills; Sam and Lee carried over; balances identical to before ✅ |

### Story 6: Things going wrong (both phones, 30 min). Highest bug yield per minute

| # | Do | Expect |
| --- | --- | --- |
| 6.1 | Ben airplane mode: add an expense, edit E5's note. Meanwhile Ava edits E5's amount. Ben back online | Both edits survive (field-level merge), no duplicate expense, no Conflicts tab appears for different fields ✅ |
| 6.2 | Both edit the **same** field of one expense offline, then reconnect | The result is explained to the user; nothing silently lost |
| 6.3 | Attach a receipt with network off, then turn it on | Upload resumes by itself |
| 6.4 | Kill the app during a save (save, then swipe away immediately) | After reopening: saved once, or clearly not saved. Never twice |
| 6.5 | Android: Developer options → Don't keep activities; walk add-expense, background mid-form, return | Form state kept or a clean restart; no crash |
| 6.6 | **Push:** Ava adds an expense with Ben backgrounded, then with Ben's app killed | Ben gets a notification both times; tapping opens that expense. Repeat reverse (Ben → Ava, iOS push) |
| 6.7 | Open an invite link for a deleted group, and a malformed link | Friendly message, not a crash or blank screen |
| 6.8 | Smallest phone or largest Dynamic Type / font size on the core loop (2.5, 2.11, 4.1) | Nothing clipped that blocks a tap; Save always reachable |
| 6.9 | VoiceOver on the iPhone for 2.5 (add an expense) | Every control in the flow is announced with a sensible name |

### Story 7: Housekeeping and exits (Ava, 20 min). Do last

| # | Do | Expect |
| --- | --- | --- |
| 7.1 | Group settings: rename, edit categories, change group currency, **Export CSV** | Export opens a share sheet; the CSV totals equal Overview |
| 7.2 | **Archive** the trip group (only for you) | Gone from Ava's Home, still on Ben's; findable under Archived; unarchive restores it |
| 7.3 | Ben: **Leave group** while he still owes | Behavior is explained before confirming; Ava's balances stay correct |
| 7.4 | Ava: delete the coffee group → Recently deleted → restore | Comes back with bills and payments intact |
| 7.5 | Settings → **Send feedback** with a screenshot | Arrives in the admin dashboard |
| 7.6 | Settings → **Privacy policy** | Opens a live page |
| 7.7 | On a throwaway account: **Delete account** | Clear warning; pending-deletion screen; other members still see the expenses that account was in |
| 7.8 | Sign out | Returns to sign-in; signing back in restores everything |

---

## 4. Logging what you find

One row per issue, in a single table (a note, a sheet, or GitHub issues), so an agent can take the list:

```
ID | Story.step | Platform | Severity | What I did | What I expected | What happened | Screenshot
```

Do not stop the run for S2 or S3. Stop only for S1 that makes the rest of the story meaningless.

---

## 5. Things that are not features but block an App Store release

- [ ] App Store / Play listing and the website promise only what this plan passed. `App_Overview.md`
      describes things that are not in the app (for example refunds, PDF/JSON export, dark mode). Fix the
      copy, do not build to match it.
- [ ] Sign in with Apple present (Apple requires it alongside Google) and in-app account deletion works (7.7).
- [ ] Privacy policy URL works and the App Privacy / Data safety forms match what analytics collects.
- [ ] Production keys only in the release build; no debug menu or test account reachable.
- [ ] Version and build numbers set; app icon correct on both home screens.

---

## 6. The 15-minute smoke run (after every fix, and on release day)

Release builds, both phones, fresh install on one of them:

1. Sign in (1.2) → create group, Ben joins by link (2.1–2.2)
2. Add one Even and one Exact expense (2.5, 2.9) and check balances on both phones (2.11–2.12)
3. Itemized bill with one web claim (3.3–3.6)
4. Pay back one expense through the payment app hand-off (4.1–4.3)
5. Offline edit + reconnect (6.1)
6. Push notification opens the expense (6.6)

After fixing a bug, rerun the smoke run **plus** the whole story the bug came from. Not the full plan.
