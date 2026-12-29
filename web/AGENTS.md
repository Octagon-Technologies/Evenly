# `web/` — the claim surface

Governs `web/**`. Two surfaces share this one Vite/Svelte bundle: the claim flow (the browser half
of `WEB_CLAIM_SPEC.md` — a guest scans the payer's QR, claims what they actually ate, and leaves as a
real person in the group, no app, no account, no password) and, as of 2026-08-04, the marketing site
(`src/marketing/` — home, privacy, terms) that lives at the same domain. `src/lib/router.ts`'s
`resolveRoute` is what decides which one a given URL gets.

## The web is the app in a browser (decided 2026-11-24)

**Every screen that exists in both places copies the app**: layout, components, wording, spacing, type and
tokens. The owner's rule is "a guest and an app user should recognise the same screen". When a web screen and
its app counterpart disagree, the app wins, and so does the app over `design/web-claim-mockup.html` and the
older `WEB_CLAIM_SPEC.md` visual rules (§2.6 "chips only" is superseded). Only behaviour the web cannot have
differs: no account screens, no offline, no push. The app-to-web screen map and the last gap audit live in
`docs/features/web-app-parity-audit.md`; update it when a screen changes on either side.

- **Port from the Compose source, not from memory.** Each web component names the Kotlin file it mirrors
  (`ui/screen/...`). Sizes are dp → px one to one; the app's type ramp is in `ui/theme/Type.kt`, radii in
  `Shape.kt`, colours in `Color.kt` (light scheme). `app.css`'s `:root` tokens are those values; the blue is
  `#2563EB` like the app's `EvBlue`. `#3762E3` is the launch/logo blue only, not a UI token.
- **The whole web app's type is deliberately larger than the app's** (owner, 2026-12-12, after testing showed
  12-14px grey text unreadable at the table). Anything a guest reads to decide is at least 15px and `--ink`
  or `--ink-2`, never `--ink-3`; item names and prices 17px. The bill card's "Claimed" and "Items total" are one size (19px), each under its own label, never a big claimed beside a small "of total" (owner, 2026-12-18). The claim
  list, welcome back and "Who are you?" headers use `components/BillCard.svelte` and the rounded "Viewing as" button
  (mockups `design/web-claim-readability-mockup.html`, `design/web-claim-header-c-variants.html` C3). Do not
  shrink these back toward `Type.kt` for parity. **The group page follows the same floor since 2026-12-16**
  (owner: "I really have to struggle to read"): expense titles 18px, amounts 19px semibold in `--ink`, nothing
  a guest reads under 15px or in `--ink-3`. Initials and "Viewing as" are the only smaller text; the bottom nav is 15px, ink when off and blue when on (owner, 2026-12-18).
- **A group-page expense row never shows the bill total twice.** It sits on the right, or beside "X paid" when
  the right side shows what you owe or "Settled". The row has no payer badge: it repeated the name and cut it off.
- **Balances never says "All settled" over a bill it could not count.** An itemized bill with no shares (nobody
  has picked, or the server withheld the split) is listed as not in your balance yet (`GroupStore.uncounted`).
- **IBM Plex Sans and Plex Mono are shipped** (`public/fonts/`, Latin subsets of the app's own TTFs). Money
  is always Plex Mono, as in the app. A fallback to the system font is a parity bug, not a style choice.
- **Mobile first, iPhone first.** Most guests open the link on an iPhone: base (393px), Pro (402px) or Pro
  Max (440px). Build and check every screen at those three widths, plus 375px as the floor. Nothing may
  scroll sideways. Tap targets are at least 44px. Desktop and iPad get a better layout later; until then the
  480px centred column stays.
- **Sheets are the app's iOS sheets** (`components/Sheet.svelte` ← `EvSheetSurface`): a floating card inset
  8px, 32px corners, a 36×5 handle, a centred 17px title, content, then the full-width primary button. No
  close ✕ (the app dropped it). Where the app pushes a screen instead (expense detail, add/edit expense),
  the web uses `components/Screen.svelte` with the app's top bar.
- **The phone's Back steps out of a layer, not off the site** (`lib/back.ts`, 2026-12-07). `Sheet`, `Screen`
  and `ImageViewer` each own one history entry while mounted, so a new overlay gets this for free only if it
  is built from them. Anything else that acts like a screen (the Balances tab) calls
  `openBackLayer` from an `$effect`. Never `pushState` directly: the stack and the entries must stay paired.
  The one-time home reads the bill and payments. A summary opened directly from home shares the list's
  Back entry and skips the done write. The wordmark waits for saves before going home. Picking your own name
  or pressing Back in the name picker keeps the session. Flow steps are layers too (2026-12-13): on `/b/` "Who are you?" is the root, and summary → claim list →
  welcome back (if that led in) → "Who are you?" (`release()`) each step back one (`App.svelte`,
  `store.claimEntry`); on `/j/` a group joined this visit returns to "Who are you?" via `forget()` (`Join.svelte`).
  The group page opens a bill as a layer over itself (`ClaimLayer`), so Back returns to the group with the name kept (a `release()` there would sign the group page out too, one
  session). On both pages the group-name filing wins over the link's own, as the name picked last (2026-12-18).
  A new step needs the same, and its effect is declared after the step it replaces so the entry is reused.
  Entries carry the page load that made them; after a reload Back steps past the old load's entries rather
  than spending presses on them. A returning guest on `/j/` lands on the group with "Your groups"
  (`screens/home/WebHome.svelte`, mockup `design/web-home-mockup.html`) one Back beneath it; Back from there
  leaves. It lists every link `session.ts` `joinedLinks()` holds a session on, read live in one `web-claim`
  `home` call (deploy the function with the bundle), and carries the one other `AppBlock`.

- **Moving around inside the site never reloads it, and the feather loader is for the first open only** (owner,
  2026-12-18). A reload plus `resolve`, `resolve`, `bill` one after another made "Pick items" take seconds.
  A bill opens over the page it was tapped on: `store.openFromGroup` draws it from the group page's own data and
  the rows `lib/prefetch.ts` read ahead, and settles `resolve` behind it. Another group, or a bill link's group,
  goes through `openInPlace` (`lib/navigate.ts`). Never use `location.href` or `location.replace` between our own
  pages. Links keep a real `href` (`/b/<token>?from=group`) for a new tab. `FeatherLoader` turns into a small
  delayed spinner after its first showing, so any later wait can use it as is. Prefetched rows older than the
  group's version are never shown: one tap rewrites a whole line, so stale rows could undo someone's pick.

**The bill page (`/b/`) is still one bill, one job.** Spec §9 holds for the claim screens: one bill's
lines, its claims and its payments, until the link is revoked or the bill is deleted. If you are adding a
second *claim* screen that is not in `design/web-claim-mockup.html`, stop and re-read it.
**A group bill's `/b/` link opens its group** (owner, 2026-12-18: every link into a group lands on the group,
every quick-split link on the bill): after "Who are you?", or straight away for a known guest, `store`'s
`#toGroupPage` does `openInPlace('/j/<header.groupToken>')`, and the group page recognises them by the
group-name filing. Only `?from=group` (the group page's own "Pick items") and quick splits stay on the claim
list. `groupToken` comes from `web-claim`'s header; an older function omits it and the page stays on the bill.

**"I'm done" on a group bill lands on the group's Balances, never on the bill's summary** (owner, 2026-12-27).
"You owe Ian $10, Pay Ian" is wrong when Ian owes the guest $50 overall. The group is re-read before the bill
closes, the payer's card opens, and a toast gives the guest's share. `Summary.svelte` is for one-time splits.

**The group page (`/j/` after "who are you?") is the deliberate exception**, decided 2026-11-23
(`docs/features/web-group-page.md`, mockup `design/web-group-page-mockup.html`): one person has the app,
everyone else uses the link. A guest sees the app's group screen: an Expenses tab (Active / All / Settled, as the
app) and a Balances tab on a bottom bar, their balances (one amount per person, the difference: `netByPair`, the twin of the Kotlin one; a settle with
no `expenseId` sends `net: true`, so **deploy `web-claim` before the bundle**, or an old function records only one side), a "Needs your pick" section for itemized bills that list them, and can
settle up, edit an expense (applies at once, logged, anyone may undo; an itemized bill opens the same Edit bill screen as the claim page, including items and all charges), add people by name
(`group-member-add`, placeholders) and add an expense (evenly, percentage, or typed items; a By-items save
lands on Finish splitting). As of 2026-11-23 adding can also start from a receipt photo
(`group-receipt-scan`, which proxies to `extract-receipt` under the service role with guest-only limits:
5/hour per guest, 30/day per group), and the payer of an expense can record a partial payment they
received on it. Still out of scope: group settings, other people's profiles, offline. Do not "fix" the group page back out on the strength of
the older spec text. That constraint does not extend to `src/marketing/`, which has its own approved
mockup (the "Finy-inspired" home/privacy/terms artifact).

**The group page's bill sheet mirrors the app's bill screen** (`docs/features/payment-proof.md`): receipt
photos, payment screenshots ("Receipt & payments") and the payments on that bill, all from
`web_group_snapshot`. Guests add a screenshot to a payment they are in through `group-payment-proof`;
adding a *receipt* photo stays app-only. **Comments are off until further notice**, as in the app: no web
UI, and `group-comment` is commented out of `web-claim`'s `ACTIONS`, so it answers 404.

**The 3px left strip on a group-page row means "you are on this expense"** (payer, a share, or listed on
the bill), the same mark as the app's `InvolvedStripWidth`. Nothing on the page explains it, on purpose.

**Pre-launch, `/` *is* the waitlist, and the page is prerendered.** As of 2026-08-18 `resolveRoute`
sends `/`, `/waitlist` and every unknown path to `Waitlist.svelte`; the editorial home page is parked
at `/home`, unlinked and `noindex`, and comes back to `/` on launch day via `PRE_LAUNCH` in
`format.ts`. There is no app to install yet, so a landing page whose job is to send people to a store
sends them nowhere.

Three things follow, and each is load-bearing:
 - **`lib/seo.ts` is the one table of title/description/canonical/robots**, applied at runtime by
   `App.svelte` and at build time by `prerender.mjs`. `index.html` hard-codes the *landing* row of
   that table; if you edit one you edit both, or a crawler that runs scripts and one that does not
   read two different pages. `/` and `/waitlist` are the same component, so both canonicalise to `/`.
 - **`npm run build` is `vite build && node prerender.mjs`.** The second half compiles the marketing
   components for the server (`src/prerender-entry.ts`) and writes one real HTML file per route into
   `dist/`, plus `dist/app.html` — an empty-`#app`, `noindex` shell that `/b/:token` and `/admin`
   are rewritten to. A static SPA that ships `<div id="app"></div>` asks a crawler to run the bundle
   before it sees a word; this one does not. It is a **prerender, not hydration**: `main.ts` empties
   `#app` before mounting, so no markup mismatch is possible on a page whose hero is an animation.
 - **The route table now lives in three files that must agree**: `lib/router.ts` (client),
   `prerender-entry.ts`'s `PRERENDERED` (which files get written), and `vercel.json` +
   `public/_redirects` (which path serves which file). Adding a marketing route means all three.

**`/help` is the help center (added 2026-11-25), and its content is one table.** `lib/help.ts` holds every
article; the route, `seo.ts` rows, `PRERENDERED` entries (`help/<slug>.html`, served by `cleanUrls`) and the
`HowTo`/`FAQPage` JSON-LD are all derived from it, and `test/help.test.ts` fails if `public/sitemap.xml` misses
one. Every `**bold**` label is copied from the Kotlin UI copy (each article names its source files), so when an
app screen's wording changes, its article changes in the same commit. The JSON-LD sits in the body, not
`<svelte:head>`, because `main.ts` empties `#app` before mounting and a head script would be added twice.

**`/waitlist` is a second visual system inside `src/marketing/`, on purpose.** Home, privacy and
terms are the editorial one: white paper, Fraunces serif accents, hairline rules. The waitlist is
not — cool ground, no white page, one bloom colour per card, sans-only display at 58px. Its mockup is
`design/waitlist-bevel.html` (the join pill's skin comes from `design/waitlist-pill-variations.html`);
`design/waitlist-final.html` is the *previous* design of the same page and is history, not a target.
Everything it owns lives under "§2 onwards" in `marketing.css`. Do not harmonise the two systems
without being asked: the divergence was the decision, not an oversight.

**The hero is now a third system, and it is animated.** As of 2026-08-18 the page opens with
`§0 landing hero` in `marketing.css` plus `src/marketing/heroLoop.ts`, ported from
`design/landing-hero-v2.html`; the editorial serif hero it replaced is gone. Cards fly into the
phone and their results fly out. **Every constant in `heroLoop.ts` was measured off a screen
capture of the reference site, not chosen** — lane convergence, perspective scale, the velocity
ramp, the pair dwell, the concurrency mix. `design/landing-hero-cards.html` is the working that
produced them and is the thing to read before retuning any of them. Two traps that already cost a
debugging pass: a hidden tab throttles animations but not timers, so the scheduler must check
`document.hidden` or cards pile up behind the phone; and headless Chrome enforces a minimum window
width, so a narrow-viewport screenshot is not evidence of a mobile bug — measure `scrollWidth` in a
real browser instead.

`src/lib/money/` is the ported split math; `src/screens/` is mostly the claim flow's Svelte surface,
frames 1-9, plus `ThankYouScreen.svelte` (feedback build-order step 5, `ADMIN_FEEDBACK_SPEC.md` §10) —
standalone and unrouted until step 6 wires up `/feedback` itself. `src/marketing/` is the home/privacy/terms pages, styled by `src/marketing.css` (`site-`-prefixed
selectors, tokens scoped under `.site-root` — never `:root` — so they can never collide with
`app.css`'s claim-flow tokens in the same bundle). `src/lib/mock.ts` is the claim flow's walkthrough
fixture behind `?mock` and is dead code in a build.

**The two surfaces do not share `#app`'s box model.** `app.css`'s old `#app` rule (fixed height,
480px mobile column) is now `.claim-shell`, applied only around the claim-flow branch in
`App.svelte`. Putting it back on `#app` itself reintroduces a 480px cap on the marketing pages —
found once already; don't reintroduce it.

## Ledger scale

Stored amounts use hundredths for every currency, including JPY. Whole yen can hide trailing zeros,
but uneven splits must display their fractional amount. Browser requests carry `ledgerScale: 2`.
Keep rejecting incompatible unversioned amounts in web-claim. Older bundles used ISO exponents.
Never rescale historical rows without evidence of how they were entered.

## The money port is a copy, and the copy is gated

`src/lib/money/` is a hand-port of the Kotlin split math — `allocate.ts` ← `Allocator.kt`,
`billSplit.ts` ← `BillSplit.kt`, `fromApi.ts` ← `BillMaterializer.kt`'s row adapters. (`itemizedShares`
was a *third* engine, ported and vector-pinned but called by nothing on either side; it was deleted with
its vectors rather than left reading as live money code.)

**Kotlin is the authority.** This port is authoritative for what the guest *sees* and never for what
the ledger *records*. If they disagree, Kotlin wins and the web is stale by one poll.

- **Never change a split rule on one side only.** Both halves land in the same commit, with a vector
  that would have caught the old behaviour. `test-vectors/README.md` is the procedure.
- **Structure mirrors the Kotlin file, branch for branch.** Resist tidying it into something more
  idiomatic: being diffable against `BillSplit.kt` *is* the safety mechanism.
- **Money is integer subunits.** No floats, no `toFixed` arithmetic. `allocate` does its
  multiply-then-divide in `BigInt` because Kotlin does it in `Long`, and a double silently rounds
  past 2^53.
- **The bill's own currency, always, never converted** (spec §12.3, answered). The app has FX
  (`refresh_fx_rates`); this bundle has none, ships no Supabase client, and has **zero runtime
  dependencies** — there is nothing to convert with and nothing to convert from. A guest converting in
  her head is a guest paying the wrong number. Do not "fix" this later by adding a rate.
- The gate is `.github/workflows/money-vectors.yml`, and `code/shared/build.gradle.kts` declares the
  vectors file as a test input so a vectors-only edit cannot pass as UP-TO-DATE.

**`/j/:token` is the group invite page, and it joins you to the group** (`marketing/Join.svelte`, state in
`lib/join.svelte.ts`, screens in `screens/join/`, mockup `design/web-group-join-mockup.html`). Client-only,
served from the same noindex `app.html` shell as `/b/`, never prerendered. It opens straight on "Who are you?" (`JoinPick`); "Not on the list" opens the "Add your name" sheet (`JoinName`, opened on its own when no names are left; mockup `design/web-join-add-name-sheet.html`). The header carries the group's proof (emoji, name,
who is in it; the "no account needed" line was dropped 2026-12-13); the separate "You're invited" landing was removed 2026-12-12
as a second screen asking the same thing. It is the bill flow's identity half and nothing more: "Are any of these you?" or a typed name makes the same placeholder member + group-scoped
session as a bill does (`web-claim` actions `invite-resolve` / `invite-name` / `invite-claim`), filed under
the group's name so a later bill link in that group recognises them. Once joined, the same page renders the
group (`screens/group/`, state in `lib/group.svelte.ts`, `web-claim` actions `group-*`). **A returning guest
opens in one call** (`JoinStore.#openKnownGuest`, 2026-12-18): `group-view` with the held session proves
everything `invite-resolve` would, and its view is handed to the group page. `invite-resolve` runs only for a
new guest or a session the server refused. A bill's redirect files its session under the invite link for this. Anyone with the app installed never reaches this page:
the link is an iOS universal link / Android App Link (`public/.well-known/`), so the page is built for the
friend without the app.

**The rewrites point at `/app` and `/`, never at `.html` files.** With `cleanUrls: true`, Vercel serves
`app.html` at `/app` only, so a rewrite to `/app.html` matches no file and 404s. That shipped once and took
down every `/b/`, `/j/` and unknown path in production while the marketing pages kept working.
`/.well-known/*` must stay reachable on the **apex** without a redirect (Apple and Google do not follow
them), which is why `split-evenly.app` is the primary domain and `www` redirects to it.

## Quick-split links are `/s/`, the same page as `/b/`

A quick split's link is `/s/<bill token>`: identical on the web, but the one path the app claims as an app
link (AASA, Android manifest), because joining from it is right for a quick split and wrong for a normal
group's claim-only `/b/` link. A bill with no items (`fixedShares` non-empty) skips the claim list and, once
the guest has a session, is the app's bill screen (`screens/OneTimeBill.svelte` → the group page's
`ExpenseSheet`): edit, pay any part, every payment, refreshed by the same change check as every page (below). It runs the `group-*` actions on
the **bill** token, which `web-claim` confines to that one bill (`resolveGroupScope` / `outsideBillScope`), so
the web bundle and the function must deploy together. `header.kind === 'quick'` names the payer instead of
the group. Person names from the API are capitalized once in `api.ts`'s `post()` (`capitalizeNamesIn`).

## The security boundary is the whole feature

**No Supabase client and no anon key ship in this bundle** (spec §4.1). Every guest read and write
goes through the `web-claim` edge function, which holds the service key and does its own
authorisation per endpoint. A browser talking to PostgREST directly turns a known internal risk into
a public breach — RLS is still `for all to authenticated using (true)`.

The bill token is bill-scoped and permanent until revoked; the session token is group-scoped and durable. They are
two different things with two different lifetimes (spec §2.2) and conflating them is the mistake that
section exists to prevent.

## Behaviour rules that look like preferences and are not

- **A claimed line is never hidden** (§2.5). Every line is always visible whatever its state; a
  claimed line changes what it *offers* you, never whether it exists. Filtering to "what's left"
  makes a shared plate unjoinable and silently wrong.
- **The claim list is the app's `AccordionCard` and `ServingsSheet`** (copied 2026-12-10): a numbered
  mark, name, "who has it" line, price, chevron; one card open at a time. A one-serving line shows "Who
  shared this?" chips for everyone on the bill; a multi-serving line opens the per-serving sheet. **A guest
  may assign anyone to any serving**, as the app's phone holder can; every tap rebuilds the line through
  `web-claim` `servings` → `set_web_item_servings` (portions `<item>__slotN`, the app's ids). Not logged
  as a change, like a join. Keep the price column fixed and never move the claim action into it.
- **An item edit is announced; joining a claim is not** (§2.7). Both apply instantly. An edit moves
  the bill total and therefore everyone's money, so it lands in the Changes to this bill card and
  the payer is told in the app; joining moves two people's with both at the table, so nothing is said.
  These look inconsistent and are not. Do not harmonise them, and **do not re-add an approval gate** —
  `store.editLine` applies, `store.undoChange` takes it back, and **anyone on the bill may undo**.
- **Changes to this bill is one collapsible card below the lines.** It merges item edits, per-field expense edits and app edits,
  newest first. It opens on your own save, keeps undone entries, and offers Undo only while the same line or field has not changed again.
- **Adding a line claims nobody.** New bundles send `add-line-once` with a durable request id and offer assignment only
  after the line is saved. Older tabs' `edit` / `add-once` ADD path still claims it for them.
- **An itemized bill uses one Edit bill screen and one `bill-edit-once` request.** Send only changed fields and their base values.
  Rebase untouched fields after STALE and ask which value to keep for overlapping changes. Replay the same request id after
  an ambiguous failure. Quantity one minus confirms removal, and excess assigned servings use the serving repair flow.
- **Account holders are on the "Who are you?" list** (§4.4, owner's decision 2026-12-16), so the list is empty
  only when a group has no members. Picking one opens that group only; never treat it as a sign-in.
- **Exact duplicate names are blocked, not warned** (§2.4), with one-tap suffixes and an always-visible
  "Wait, I am that Purity" escape hatch.
- **Serving taps show at once; every other write waits for the server** (decided 2026-12-11, replacing §6's
  blanket "no optimistic writes" for this one path). Testing showed friends re-tapping a chip that took 1–2s,
  piling up saves. So `store.setServings` redraws immediately (`withPendingServings` lays the unsent taps over
  the server's bill with the server's own row ids). Rapid taps on one line merge into one save of its latest
  state, one save per line at a time, and a refused save puts the line back with a "Try again" in the dock.
  The §6 promise still holds by other means: "Saving…" shows until the server has every tap, "I'm done" and
  "Use a different name" wait for them, and leaving with taps unsent asks first. Don't widen this to money
  edits or payments without the same four guards.
- **Other people's changes arrive by asking, about every 3s** (`lib/changePoll.ts`, all three pages: claim,
  one-time bill, group). The page asks `web-claim` `version` for the group's `group_activity.bumped_at`, the
  app's doorbell, and re-reads in full only when it moved, plus a full read every 30s for what never rings it
  (a rename, a revoked link). A write that returns the bill also returns its version, so the page's own save
  never triggers a second read.
- **Requests go as `text/plain`** (`api.ts` transport), which makes them CORS "simple requests" with no
  OPTIONS preflight: that preflight was a whole extra round trip on most calls. Never add a custom header or
  switch back to `application/json`, or the preflight comes back.
- **Every request pins `web-claim` to the database's region** (`?forceFunctionRegion=us-east-1`, `api.ts`
  `FUNCTION_REGION`, 2026-12-18). Unpinned, Supabase runs it nearest the guest, and each of an action's ~10
  serial queries then crosses an ocean: from ap-south-1, `group-view` was 2.7s p50 and opening a group link
  about 6s. Never drop the parameter or swap it for the `x-region` header (a preflight). Move it with the DB.
- **The app prompt is a block on "Who are you?" only** (decided 2026-12-10, superseding §2.8's
  one-line footnote): `components/AppBlock.svelte`, an app icon, a title and one button. Android uses an intent with a Play
  fallback, iPhone a scheme with a small store link. It opens
  the app where a deep link exists (`splitevenly://j/<token>` on the invite page, `splitevenly://s/<token>`
  on a quick split), else goes to the store picked
  by user agent (`storeUrl()`, the waitlist while `PRE_LAUNCH`). It sits under the names, never above
  them, with nothing to dismiss. The one other place is the foot of "Your groups". Nowhere else: the `InstallLine` footnote (summary, gone, expired, dead invite)
  was removed 2026-12-13 as noise that buried the page's real action. Welcome back has no app prompt (removed 2026-12-12). The one-time bill page (`OneTimeBill`)
  has no app prompt at all; its footnote was removed with the same decision.

**The claim summary is direction B of `design/web-claim-summary-directions.html`** (owner, 2026-12-13): a
blue header with the expense title, the group, what you owe and to whom, then "What you had" with name chips
(two, then "+N"). "Pay {payer}" opens `PaySheet`: amount (typing anything but the full amount flips to "Part
of it"; the group page's `SettleSheet` has the same All of it / Part of it toggle, owner 2026-12-18), then the payer's app pre-filled via `lib/payLink.ts` (a port of `DeepLinkBuilder.kt`, USD only; keep
the two in step) and "Did it go through?", or copy-and-confirm for Zelle, or just "I paid" with no app. The claim list's bill card has an "Edit" pill that
opens `screens/EditBill.svelte` directly. The group page's itemized `ExpenseSheet` uses the same editor and
Changes to this bill card.

## Toolchain

Node ≥ 22.6. Tests run straight off the `.ts` sources via type stripping — no build step and no test
framework, because a money gate that needs a toolchain is a money gate that gets skipped.

```bash
cd web && npm ci && npm test && npm run typecheck
```
