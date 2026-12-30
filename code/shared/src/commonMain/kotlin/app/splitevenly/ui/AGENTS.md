# `ui/` — Compose screens, navigation, copy

Governs `ui/**` in `commonMain` plus the `ui/theme/SystemBars.*` actuals. This is the largest layer in the
app (~15.7k lines across 77 files, verified 2026-07-23), and the one where a mistake is visible to a real
person. Money math lives in `../domain/AGENTS.md`; persistence in `../data/AGENTS.md`.

**`design/` is the visual source of truth.** The Claude-Design export is blue/light and intentionally
**overrides** the older spec's dark/green. Do not "fix" the UI back toward the spec.

**Use the living catalog before inventing a component treatment.** `design/system/` documents the
current foundations, `Ev*` variants, patterns, screens, and flows in an editable website. When a
shared component, theme token, route, or screen changes, update its catalog entry and run
`node design/system/scripts/check-design-system.mjs` from the repo root in the same change. Compose
remains authoritative for shipped rendering; the catalog is authoritative for discoverability and
design intent.

## Before you write Compose

1. **Mock it first.** For any new screen or non-trivial UI change, produce a faithful visual mockup for the
   owner to react to *before* writing Kotlin. Naming, controls, density, and flow get settled in the mock.
   This has repeatedly surfaced simplifications that would have been expensive to discover in code.
   **Mock text is held to the copy rules below, not drafted loose:** no hint line under a control, no caption
   under a button restating what it does. If the screen already makes it clear, the text goes (owner call,
   2026-12-15, on "Tick what you're paying off" and "This clears all 3 ticked expenses").
2. **Run the `ux-firsttimer` skill in build-time mode before calling it done.** Walk the flow cold as the
   relevant persona (usually Sam the invited friend or Diego the dinner claimer — the low-patience ones) and
   clear every P0/P1. The author's curse of knowledge makes everything feel intuitive; it usually isn't.
   "Compiles and runs" is necessary, not sufficient. The bar is **a confused friend could do this unaided.**
3. **Never leave a silent dead end.** Keep action buttons live and validate on tap, showing what's missing
   (hint plus tap-to-reveal). Do not grey out a control with no cue explaining why.

**Pull to refresh goes through `SyncRefresh`** (`docs/features/pull-to-refresh.md`), wrapped at the route or
tab host, never inside a screen: the group tabs (`GroupHomeScreen`), expense details and Assign the items
(`EvenlyNavHost`). The wrapped screen must scroll, empty states included, or the pull never starts.

## Screens stay DI-free — Route wrappers do the wiring

Screens take plain callbacks so `@Preview` works. The **Route wrapper** in `ui/navigation/` is what
`koinInject`s the repositories and binds the callbacks. Never `koinInject` inside a screen Composable, and
never put `deleted_at`, conflict resolution, or any other data-safety logic in a Composable or a wrapper —
that belongs in the repository layer.

## Navigation

**Tap callbacks in the graph go through `ScreenTaps.kt`** (`goBack(entry)`, `open(entry, route)`), never a bare
`popBackStack()` or `navigate()`. A screen stays tappable while it fades out: a second fast Back closed Home
and left a blank window, and a second fast tap opened the same screen twice.

**Tabs are screen *state*, not routes.** Both the app-root nav (`ui/navigation/MainShell.kt`, rendered at
`Route.Home`) and the in-group nav (`GroupHomeScreen`) keep their tabs as a `remember`ed enum inside a single
destination. Two reasons, both load-bearing: Back never cycles through visited tabs, and there is no
enum nav-arg to crash the Native NavHost. In a group, Expenses is the home and the other tabs are its children:
Back (system or the top arrow) from any of them goes to Expenses, and from Expenses leaves the group.

**A type-safe nav `Route` arg that is an enum crashes the NavHost on Kotlin/Native.** Use `String` — the tab
arg does. This is the single most repeated iOS-only crash in this repo.

`MainShell` holds three root tabs: **Groups**, **People** (`docs/features/people-tab.md`) and **Settings**,
where Settings *is* `ProfileScreen`. Only Groups and People are on the bottom nav; the avatar in each of
their top rows opens Settings, and Settings' back returns to whichever of the two opened it. While the nav
shows, the content box consumes the navigation-bar inset so Home's bottom pill doesn't double-pad. Opening
a group is a full-screen push *over* the shell. There is **no standalone `Route.Profile`**.

**A quick split never shows a group screen** (docs/features/one-time-splits.md). It is a hidden one-bill
group (`Group.isQuick`); `Route.GroupHome` is wrapped in `QuickSplitGuard`, which sends every door that names
a group (Home, a notification, finishing a join) to `Route.QuickSplit`, which lands on the bill or resumes the
editor. **No bill means unfinished for its creator and not downloaded yet for anyone else** (`resolveQuickSplit`);
never tell them apart by sync state, the hidden group uploads before its bill exists. Don't add a group-only route without the same guard, and don't word quick-split copy as "group".

**Home's tabs say what kind of thing it is, never where it is in its life** (`design/brainstorm/home-tabs-and-put-away.html`).
All · Groups · One-time is the whole tab bar (`HomeFilter`); archived, deleted and settled one-time bills sit
behind the single "Put away" row (`Route.PutAway`, an accordion with exactly one card open). Don't add a fourth
tab for a lifecycle state. Every Home card archives or deletes by long press *and* left swipe
(`EvSwipeActions`); archive answers with Undo, not a dialog, and a group's Delete leads with
"Archive instead" over Cancel and Delete (leaving is in Group settings only).

**A push disposes the destination underneath, so `remember` in a Route wrapper does not survive Back.**
Anything a wrapper must keep across a push (a one-shot gate's answer, a completed check) belongs in a
ViewModel scoped to that back-stack entry, which lives until the entry is popped. `HomeGateRoute`'s
pending-deletion check held its result in `remember` and so re-ran on *every* Back into Home, blanking the
screen behind a network call each time — the window background reads as black on iOS. The related rule:
**a route wrapper must never render nothing while it waits.** Draw the `page` color, or the window shows
through.

## System bars blend via the theme, edge-to-edge

`StatusBarScrim` (in `EvBars.kt`) paints the `page` color behind the status bar, and
`EvBottomNav(navBarInset = true)` paints `page` behind the nav bar. **Each chrome owns its own inset** — do
not wrap a whole screen in `systemBarsPadding()` when it uses the scrim, or you double-pad. Status-bar *icon*
contrast is driven from the active theme (light/dark), never from the OS setting and never with
per-platform color code. A screen with dark art behind the status bar (sign-in) calls `StatusBarIcons(light = true)`,
which gives the theme's contrast back when the screen leaves.

## Brand assets have exactly one source

The Evenly feather is a traced outline that lives **only** in `components/EvWordmark.kt`
(`EvenlyMark` + `EvWordmark` + `EvWordmarkStacked`). The Android launcher vector drawables and
the iOS icon PNGs are *generated from that same outline* — if the mark ever changes, regenerate them
rather than hand-editing one and letting the two drift.

`screen/SplashScreen.kt` holds `EvenlySplashBlue`, which is deliberately **not** a theme token: the
Android `windowSplashScreenBackground` and the iOS `UILaunchScreen` colour are baked into resources
that cannot read the Compose theme, so all three must be edited together. White-on-blue is why the
splash needs no dark-mode variant. See root `AGENTS.md` §4.8. Both OS launch screens are plain blue
with no mark: `SplashScreen` draws the feather in (the web `FeatherLoader` animation, without its ring)
and `App.kt` keeps it over the start screen until one full draw has played.

Components use the **`Ev` prefix** (`EvButton`, `EvChip`, `EvDragSheet`). The old `Sc` prefix was
ShareCost-era and is fully retired; do not reintroduce it.

## Design tokens that bite

- **Section titles and the bottom nav are ink, never grey** (owner, 2026-12-18: grey was hard to read). The
  `sectionLabel` style is ink; an unselected nav tab is ink and a selected one blue. Don't copy them back to `ink3`.
  A field's label (`EvFieldLabel`, inside `EvField`) is ink 15sp, the same as "Items" (owner, 2026-12-25); never a grey 13sp one.
- **Text that carries information is never under 12.5sp** (owner, 2026-12-25: 11-13sp was too small in the hand on both
  OSes). Labels 12.5, captions 13.5, support text 14.5. Smaller is only for avatar initials, count badges and thumbnails.
- **A box around text sets a minimum height, never a fixed one** (`heightIn(min = …)`): the phone's largest text size
  doubles the text, and a fixed chip cuts it in half. Text inside a shape that can't grow (avatar initials) is sized in dp.
- **Use `c.blueText` for foreground blue text and icons.** `c.blue` is fill-only — it blends into the page in
  dark mode and the text disappears.
- **Owe/owed colors are deliberate, not a bug:** amber for "you owe", green for "you're owed / settled". The
  palette intentionally departs from the "never green" principle *only* for settle-up states. Audit for
  consistency; do not revert these to blue.
- **Sheets:** `EvDragSheet` is draggable; `EvSheetScaffold` is fixed-height. Both leave the page behind
  unchanged by default. Use `dimBackground = true` on `EvSheetScaffold` only when a dimmed backdrop is intended.
  The sheet top is native per OS (`EvSheetChrome.kt`): iOS gets a grabber and a centered title; Android
  gets the Material 3 drag handle and a left title. **Neither draws a ✕**, and neither does
  `EvModalScaffold` (owner call, 2026-11-24, `design/brainstorm/close-button-audit.html`). Every bottom
  sheet closes on Back, a tap outside, and a swipe down **anywhere on it** (`rememberSheetSwipe`: a
  scrolling body hands over its pull once at the top, and only under a finger, because Compose reports its
  own scroll of a focused field into view as user input). A hand-rolled sheet (`CameraPermissionSheet`) must
  use the same helper. With the keyboard up, a sheet sits right on it: `imeAndDoneBarPadding` pads only
  the part of the keyboard that overlaps the container (a group-page sheet already ends above the tab bar).
  **Every screen makes its own room for the keyboard.** iOS no longer slides the whole view up
  (`OnFocusBehavior.DoNothing` in `MainViewController`; the slide pushed the header and Save off the top), so a
  field low on a new screen stays hidden unless its container has `imeAndDoneBarPadding` or `imePadding` before
  `verticalScroll`. `EvSheetScaffold` and `EvModalScaffold` already do.
  The keyboard "Done" bar (`EvKeyboardDoneBar`) shows only for a keyboard with no return key (number pad,
  multi-line). A single-line `EvTextField` hides it (`claimsReturnKey`), and its return key does the action. A centered pop-up that is a confirm or a small form ends with a "Cancel"
  (`ButtonVariant.Dismiss`); a picker that applies on tap needs none. Don't add a per-screen ✕.
  **Overlays go after the screen they cover.** One emitted first is painted underneath: the tap looks dead and
  the unseen dialog takes the next Back. `SaveIssue` lifts itself with a zIndex, so a route may call it anywhere.

- **An icon-only button needs a spoken name.** Pass `label` to `EvIconButton`; Back and Close name themselves.
  Don't add a second `contentDescription` on its modifier, or VoiceOver reads "Back, Back".
- **Buttons never cast a shadow** (`design/brainstorm/button-states-v2.html`). Primary is filled blue,
  Secondary a hairline outline, on both OSes; size, label and pressed feedback follow M3 on Android and the
  HIG on iOS (`EvButton`). **Pick the secondary by layout:** a button that backs out of the action stacked
  right above it ("Cancel", "Keep editing") is `Dismiss`, plain text on iOS and outlined on Android. A
  side-by-side row or a stacked *equal* choice uses `Secondary`, because plain text there reads as one
  button and a stray label (`design/brainstorm/ios-secondary-buttons.html`). **Red is one style:**
  `Danger` is a solid `dangerFill` with a white label, for the button that opens a destructive confirm and
  the tap inside it alike; never the blue Primary, never a red outline. **Tonal is rare:** only a second
  action that must be easy to spot without competing with the screen's main one ("Pick your items");
  anything that backs out is `Dismiss`, an equal choice `Secondary`. Outlined and plain buttons press to a
  neutral ink layer, never a wash of their own blue. Only Android's FAB and the
  Home "New" bar keep a shadow, M3's neutral FAB elevation.

- **The 3dp left strip on an expense row means "you're on this"** (payer or a share holder,
  `ExpenseItemUi.involved`), in `c.blueText` because the fill blue sinks into the black dark page. It is
  never explained in copy and is not a status: a settled expense keeps it. The web group page draws the
  same mark (`docs/features/web-group-page.md`).

## Copy rules

**User-facing copy is concise and functional, never explanatory marketing.** A subtitle or caption earns its
place only if it tells the user something they'd otherwise be confused about — a constraint, a warning, or
what happens next ("It uploads after you save."). Cut copy that describes or sells the feature. Both of these
were removed for describing the *design* rather than anything the user needed to act on:

> ~~"Pick once — you'll get a focused editor."~~ ~~"Balances are shown per person and never simplified
> across the group."~~

When unsure whether a line earns its place, ask: does removing it leave the user unable to *do* something, or
just unable to appreciate the reasoning? If the latter, cut it.

**Never use em dashes (—) in user-facing strings.** Hard rule, no exceptions. Rewrite with a period, comma,
or parentheses ("It uploads after you save." not "It uploads — after you save."). Scope is Compose
`Text`/caption/subtitle strings actually rendered to users — **not** code comments, KDoc, or commit messages.
No hook enforces this any more, so check your own string literals before finishing. If a dash is
genuinely required (a rendered document, a test fixture), say why in a comment on that line.

**A person's name is shown through `capitalizeName`** (`domain/people/People.kt`): "purity" renders
"Purity", inner capitals ("McDonald") untouched (owner call 2026-12-01). Wrap it where a read-only name map
is built (`nameByUser`, `toMemberRows`) or at the `Text`; never where the name is saved back, so a name is
stored as typed. "You"/"you" is never passed through it.

**Avoid jargon.** Grep new user-facing strings against the `ux-firsttimer` skill's jargon blocklist before
finishing.

## Feature-specific screen rules

**The split-by-items flow** (`docs/features/split-by-items-flow.md`): a scan fills the items in place on
Add expense (the separate receipt review screen is gone, W3); every saved-bill entry (just saved, group home, expense details) lands on the
`FinishBill` chooser; the phone path is the `BillAssignScreen` accordion; both paths meet at `BillReview`,
whose exits all go to expense details over group home (`exitBillFlow` in `EvenlyNavHost.kt`).

**"Assign the items" (`BillAssignScreen`) is assignment-first.** The person holding the phone taps who had
each item, **for anyone — app user or not** (proxy assignment writes claims and portions on their behalf).
Simple items are inline tap-chips; a line with several servings, or too many assigned, opens `ServingsSheet`.
That sheet is a draft saved on close, except repairs (take off, make it N again), which save per tap. One serving
is open at a time and **picking someone never moves to the next one** (owner call, 2026-12-24): servings are often
shared, and moving on made the second person impossible to add without reopening it. **Ordering is
`domain/expense/AssignOrder.kt`, never the screen:** the open card never moves under the user's finger, and
a completed card joins the bottom of "Assigned" only once focus leaves it. The session lives in a ViewModel
on the ClaimBill entry, so review/progress push and pop without losing it; "Assign" from those screens pops
back to that entry with a focus request (`openAssign`) rather than stacking a second accordion.
The dashed "Add someone" chip, on a card or inside a serving, opens `PeoplePickerSheet` (`bill/PeoplePickerSheet.kt`): the whole group plus
anyone on the bill, the line's current people ticked and tagged, and a create row. It writes nothing until
Done, because the forgotten person is usually already in the group, not new. Reuse it for any other
"who's in" question rather than adding another picker.

**The payer's three web-claim screens** (`BillReviewEditsScreen`, `BillClaimProgressScreen`,
`BillShareLinkScreen`; wired in `ui/navigation/WebClaimRoutes.kt`) are reached from the chooser's QR option
and expense details. The assign screen's ⋯ menu was removed (owner call, 2026-10-03: not intuitive). Three rules that look like taste
and are not (`WEB_CLAIM_SPEC.md` §2.7, §2.9, §3.9):

- **"What changed" reports; it does not adjudicate.** Every change on that screen has already applied
  (`WEB_CLAIM_PATCH_PLAN.md`). Editing a line moves the bill total and therefore everyone's money, so
  the payer is *told*; joining a claim moves two people's with both at the table, so nothing is said.
  That asymmetry is the announcement, not a wait. Do not harmonise the two, and do not re-add an
  approval gate. **No "undo all"** either, and no rights hierarchy: anyone on the bill may undo, an undo
  is itself an attributed entry, and the log is the tiebreak. The banner clears by being **read** (a
  device-local marker in `SecureStorage`, `changesSeenKey` in `WebClaimRoutes.kt`), not by deciding.
  **A notification that clears itself needs a durable door beside it.** The "What changed" row in
  the assign screen's ⋯ menu was that door and went with the menu; until a replacement lands, reading the
  banner once puts the record of who changed what, and the undo with it, out of reach.
- **The bill QR and the group invite are different links and stay apart.** Per-expense, permanent until
  revoked vs. the whole group (joinable on the web without the app, `web/src/marketing/Join.svelte`).
  Build and parse invite links only through `domain/group/InviteLink`: the shared form must carry
  `https://` (a bare `split-evenly.app/j/…` was searched, not opened, by QR scanners), and incoming links on
  both platforms go through `PendingInvite`, never a `navDeepLink` (Android-only, and lost on `onNewIntent`). The QR leads; the invite is the tertiary text button. On the expense detail the bill's link and QR
  sit behind the share icon in the top bar (itemized bills), never in `BillPickCard`, and the group sheet is titled "Invite to group".
  "Join with a link" accepts both kinds: a pasted `/b/` or `/s/` goes through `billTokenFrom`, joins if it is a
  one-time split, and otherwise opens the bill's web page, since a group's bill link never grants membership.
  The share screen shows the link as copyable text under the QR (owner call, 2026-11-22: the "this bill
  only" scope note was removed). The link is shared with its `https://` scheme, same reason as invites.
- **"Hasn't opened the link" is only said about someone without the app.** An app member who simply
  hasn't claimed gets different wording, because telling the payer to re-send a link to somebody who
  was never going to use one turns a nudge into noise. Same reason the freshness line degrades from
  "updated just now" rather than lying.

**A bill's date is a day, never a time** (`docs/features/bill-dates-and-payments.md`). It shows as the
"Date" chip beside the title (`TitleWithDateRow`, `expense/ExpenseDateField.kt`) on the add-expense editor
and the bill editor, and defaults to `Clock.localToday()`. Never `todayUtc()` for anything a
person reads: that is the FX rate key only, and it filed a bill added after midnight in Nairobi under the
day before. A receipt's date fills the chip only through `trustedReceiptDate` and only until someone picks
one by hand.

**On a bill, payments live on the bill row, not in a section of their own.** Each debtor row ends in a balance chip
("210 left ›", `BalanceChip`) for the bill's payer on every row and for each person on their own; it opens
`RecordPaymentSheet`, whose History card is where a payment is edited or cancelled
(`expense/BillPaymentSheets.kt`). "Edit bill" never edits a payment.

**The Members sheet is a stack of pages, not a stack of sheets** (`screen/group/MembersSheet.kt`,
`design/brainstorm/add-member-pages.html`). "Add by name" and "Show QR code" slide in inside the same sheet with
a back arrow; never close the sheet to open another one out of view. Adding by name lives only there (Group
settings has no add row). The add page keeps the keyboard up after each add and hands focus back to the field,
because `EvButton` clears focus on every tap. Don't prewarm the iOS share sheet on a likely tap: it blocks the
main thread for about a second and freezes whatever the person taps next.

**Every field that adds a person by name shows `EvNameMatches` under it** (`components/EvNameMatches.kt`):
whoever is already in the group (or on the one-time list) whose name starts with what is typed, with a pick
action, and on an exact match "Someone else named X", which asks for a last name or initial. A group never
holds the same name twice in any case or spacing (`duplicateNameOf`); a new add-person field uses this too.

**A new expense starts with the last one's people, plus anyone it could not have left out on purpose**
(`startingParticipants`): whoever joined since, and the viewer until they have added an expense here.

**The participant picker scales with group size.** ≤6 members render as inline select-all/deselect toggle
chips; larger groups collapse to a summary row that opens a searchable member-picker sheet. Same underlying
selection state either way.

**Group home surfaces unresolved bills.** The "Needs your pick" card is fed by
`BillRepository.observeUnresolvedBills`, filtered to bills with an unclaimed line where you are a participant
who has picked nothing yet (you may be one of the missing people). Bills you've picked on live on the bill
itself, not here. Tapping one opens the `FinishBill` chooser. Item progress and your
own done state are separate facts and the copy keeps them apart. A bill is unresolved when a line still needs someone *or* a participant hasn't marked
done — **claiming is not paying.**

**The bill editor takes either price.** Type the per-unit ("each") *or* the whole-line ("total of N") — the
other derives and the last-touched field is truth (`EditBillItemUi.driver`), so a receipt's line total goes
in without dividing by hand. A named line at 0.00 is a free line (a scanned
"No bean sprouts") and never blocks Back; when Back does refuse, `LeaveBillNotice` scrolls itself into view. The extras card is deliberately lean: no per-line split choosers, and the
discount reads as a deduction (leading "−" plus caption), not a plain positive.

**Every list shows one amount per person, the difference** (D-02, `../domain/AGENTS.md`,
`design/brainstorm/people-netted-final.html`). The group **Balances tab is the People list** fixed to one
group (`GroupPeopleRoute`), so the two cannot disagree; Home and Overview read `observeBalances`, which is
netted too. A person is under *Owe you* or *You owe*, never both in one currency. Never add a "both ways" tag
or a net/gross switch (rounds 2 to 5, dropped by the owner): the breakdown lives on the person's page. A row
shows its groups as pills that never expand (`GroupPillRow`); wherever a list is cut short it says "+N others". **Paid-up people stay
on the list**, greyed under *Paid up*, newest payment first; quiet for over 30 days folds under *Earlier*. A
person's page splits into Expenses (Still owed above Paid back) and Payments tabs, so a payment never sits in a
list of bills looking like one (`design/brainstorm/person-history-final.html`); nobody's page is ever empty once
they have dealt with you. Label directions by name ("Cynthia owes you"), never "she": the app does not know
anyone's pronouns. **Anywhere a payment can be recorded, it can
be changed there, visibly:** `PaymentListSection` rows carry a chevron into the sheet that names the actions
(screenshot, Change amount, a red Remove payment; `design/brainstorm/payments-collapsed.html` option A), fold
to the newest two outside the Payments screen, and show a screenshot only once there is one. `PaymentEditOverlays`
(`settle/PaymentEditing.kt`) is the one action-sheet → edit-sheet path behind the People person page and
Payments. **Settle** (`SettlePersonScreen`) opens only from the person page, keeps its group filter, and asks for
that page's amount: both directions with ticks, one fixed total, one button. Paying less happens on
`RecordPaymentSheet`, never by editing the total. Every sheet that records a payment against what is owed (both
`RecordPaymentSheet`s) asks through `EvPayAmountPicker`: the field reads "of <owed>" over an All of it / Part of it
toggle, the web Pay sheet's pattern (owner, 2026-12-18), because a pre-filled field alone did not read as editable. Reuse it for a new payments list rather than re-wiring the sheets.

**A netted payment reads as one entry.** The row shows the cash, with "$20.00 cancelled out" under it. In one
group's filter it names the other group ("$20.00 cancelled out with Flat bills"), and a group with none of the
cash reads "Cancelled out with Lisbon". When several groups shared the cash the split is unknown, so say "Part
cancelled out" and no number. Tapping any of these opens the whole payment (`PaymentUi.whole`).

**Receipt scans are unlimited and free.** Every scan entry point goes directly to source selection and
the OCR request. There is no local allowance, meter, upgrade prompt, or paid fallback. A server 429 is
still a short abuse-protection cooldown and must be explained as a retry-later state, never as a quota.

**The camera goes through `CameraPermissionGate`, never straight to the picker.** `rememberCameraPermissionGate()`
at the top of a route wrapper, every camera-capable source handler passed through `gate.wrap { ... }`, and
`CameraPermissionGateHost(gate)` **last** in the function (an overlay emitted after the screen draws
underneath it). Only `PickSource.Camera` is intercepted. The sheet is
deliberately **undimmed**: the scan card stays legible behind it, so it reads as part of the screen rather
than a trap door. Both halves of the drawn system dialog are live and do what they depict, because a drawing
of a button that swallows taps is the dead end the gate exists to remove. Four entry points across
`LedgerRoutes`/`BillRoutes` share it; a fifth that skips it is an iOS-only grey-viewfinder bug that Android
testing cannot surface. See `../platform/AGENTS.md`.

**Add expense reads its receipt on attach** (`ReceiptQuickRead.kt`, `AddExpenseReceiptCard`). The card's
three sources open the camera, photos or files in one tap, with no sheet between. One receipt per expense,
so a pick replaces. The quick read fills **only empty fields** (`receiptFill`): a typed title or amount is
never overwritten. Filled fields look typed by hand, without a marker. The centered reading card locks
the editor until the combined read hands over. Clear focus and hide the keyboard before opening a source
sheet. Cancel invalidates the read and drops the pick for good, back to the scan card (no Undo).
Rejected picks are discarded too, preserving earlier pages and fills. Unreadable closes the card and shows an inline notice
until the next pick. Only Offline and Cooldown offer Skip reading, which keeps the attachment. Back
takes the quiet action shown on the card. A printed restaurant or bar receipt (`ReceiptSummary.looksItemized`) is also
read line by line on the same pages (`onItemizeReceipt`, never a re-pick). That read starts with the quick
read, not after it (`ReceiptQuickRead`): it needs nothing from it, and waiting cost ~1.4s; the price is a Sonnet
call on receipts that turn out not to be itemized. Two or more named lines switch
it to By items. The editor opens on the server's **first draft** and the slower read checks it (`ItemCheck`,
`settleScan`): "Double-checking prices" sits in the items header so nothing below it moves, Save waits, and any
price that changes is named in a notice and never saved unseen. A line someone edited while waiting stays theirs.
An editor that already has items waits for the full read (`editorHasItems`), so Add or Replace is asked once.
The scan picks the tile **only while nobody has tapped one**, and no note says what it picked: the highlighted
tile is the answer. The category picks itself from `guessCategory` until someone picks one by hand.

**Report and block go through `Moderation`** (`navigation/Moderation.kt`, `docs/features/report-and-block.md`):
`rememberModeration()` in the route, `ModerationHost` last. A blocked person's bills arrive already named "Hidden bill",
so a screen shows `Expense.title` as usual; anything that **saves or shares** a bill's name reads `realTitle`, or it
renames the bill for everyone. A new screen showing someone else's photo passes the viewer an `onReport`.

**Export lives in Group settings and nowhere else.** The Overview tab used to carry an "Export as
image" button wired to an empty lambda and an "Export" chip in its app bar that `EvChip` gives no
`onClick` at all, so neither could ever do anything. Both are gone. If export returns to Overview it
ships with a working callback, or it does not ship.

**Export is always free.** Group settings invokes the CSV export directly after membership checks; it
must never branch to a tier gate or upgrade prompt.

**Removing a receipt that isn't saved yet is final, with no confirm and no Undo** (owner, 2026-12-28): Add expense
goes straight back to the scan card, whether the read was running or done. Only a *saved* receipt gets the strip's
"Receipt removed · Undo": `onRemoveReceipt` then returns an `UndoRemoval` (null means final), and the soft-delete
waits out `RECEIPT_UNDO_MS` in `DeferredRemovals`, on its own scope so a Save-and-leave still completes it.

**Receipts are viewed *in-app*, never handed to an external browser.** Tapping a receipt opens the
full-screen `ReceiptViewerScreen` — a `HorizontalPager` over the expense's receipts with a bottom thumbnail
filmstrip; images pinch-to-zoom and PDFs render natively via the `PdfRasterizer` platform abstraction
(pages rasterize lazily, only when a PDF is actually opened, never for the filmstrip). The old
`UrlOpener.open(receipt.url)` hand-off is **gone** — do not reintroduce external receipt opening.

## Size ceilings

**600 lines per file.** New surface goes in a new file.

**Known offenders, quarantined** (counts re-verified 2026-11-22 with `wc -l`; every one of them had
drifted since the last check, which is the usual way a ceiling stops being one):

| File                                        | Lines |
| ------------------------------------------- | ----- |
| `ui/screen/bill/BillEditScreen.kt`          | 1238  |
| `ui/screen/expense/ExpenseDetailScreen.kt`  | 1132  |
| `ui/navigation/LedgerRoutes.kt`             | 795   |
| `ui/screen/auth/WelcomeScreen.kt`           | 740   |

**Add expense is one screen** (W3, 2026-11, `design/brainstorm/unified-add-expense.html`). There is no
up-front chooser and no restaurant prompt. The order is fixed in every mode: receipt card
(`AddExpenseReceiptCard.kt`), Title, Amount (`AmountField` in `DivideSplitBody.kt`), How to split
(`SplitModeTiles.kt`: Evenly · Percentage · By items), then people and payer (`PeopleAndPayerRows`) and the
split itself. `AddExpenseScreen.kt` keeps the shell: state, the tile switching, and the sheets.
`DivideSplitBody.kt` holds `DivideSplitState` and the per-person preview; `bill/ItemizedExpenseBody.kt` holds
`ItemizedBillState`, and `bill/ReceiptItemRows.kt` the item rows both editors share. **A row shows its name and cost
once:** as text while closed, only in their fields while open (owner call, 2026-12-24). **By items has no Amount field:** it folds away (animated) and the
total adds up under the items, because a read-only Amount read as one more box to fill in (owner call, 2026-11-28).
**By share and Exact are paused, not removed:** `SplitMode` keeps all four wire values, and a saved Share
or Exact expense opens with a fourth tile in its own mode so it edits without loss. Switching tiles never
drops the amount or the items before Save. Edits hide By items (a saved expense can't become a bill in
place). **`BillEditScreen` still has its own copy of the item-list body**, deliberately.
**A scanned receipt that repeats an expense gets a warning card** (W4, `DuplicateExpenseCard.kt`) under the
receipt row: same total, a date within a day, and the merchant's name in the title
(`domain/expense/DuplicateExpense.kt`, unit-tested). Candidates are this group's expenses plus the user's
one-time splits (`DuplicateCandidates.kt`). It only warns: "Add anyway" hides it, Save never blocks.

**The bill editor owns the payer and the roster too** (2026-08-08): "Paid by" (`bill/BillPayerRow.kt`,
reusing the add-expense `PayerSheet`) sits *below* the people, same order as the add-expense editor, and
the roster moved to `bill/BillPeopleSection.kt`. **A sheet or `EvModalScaffold` must be rendered outside any
scrolling `Column`, including another sheet's body** — inside it, its own scroller is measured with an
unbounded height and Compose throws. That is why both files export a row and its sheet separately, and why
the screenshot question is a `ProofConsent` asked from the tile and a `ProofConsentHost` rendered last. Taking someone off the bill discards their claims, so that case confirms first; changing the
payer never does.

The rule for the offenders above is **do not grow them.** When you make a substantial change inside one,
extract the section you touched on your way out. Do not propose a big speculative rewrite — report the delta, not the
backlog. (`data/repository/BillRepositoryImpl.kt` at 804 is the one offender outside this layer.) Counts
verified 2026-08-03; the earlier figures for `LedgerRoutes` (580) and `BillRepositoryImpl` (636) had
gone stale, which is the usual way a ceiling stops being one.

The old 598-line `BillClaimScreen.kt` was replaced (2026-09-30) by `BillAssignScreen` + `BillAssignCard` +
`BillClaimModels`, each well under the ceiling. Keep new bill-flow surface in its own file.
