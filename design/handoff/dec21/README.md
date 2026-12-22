# Dec 21 handoff: approved mockups for Codex

Claude designed these screens. The owner approved them on 2026-12-22. Build them in the matching
`codex/dec21-*` worktree. The PNGs show each state. `mockups.html` is the clickable version: open it
in a browser and use the phones marked "Try it" to see the motion and behavior.

Copy in the PNGs is final. Match it word for word, with no full stop at the end of short status lines.
`design/` colors, fonts (IBM Plex) and icons still apply. Follow the repo's `AGENTS.md`: both platforms
compile, run on the iOS simulator, no em dashes in user-facing strings.

## 1. Join a group (`join/`, worktree `codex/dec21-group-joining`)

- `00`: members and "Are any of these you?" on one screen. Rows are each placeholder name plus
  "No, I'm new here". The button is always live. Its label follows the choice: "Join as Steve",
  "Join as Steve and Alex" or "Join as a new member". Tapping it with nothing picked shows `05`.
- `01`, `03`: the confirm sheet is **one card**. With several names, each name is a small subtitle
  over its expenses, and a single combined "You'll owe" total comes last. With one name there are no subtitles.
- "No, I'm new here" joins directly. There is no extra "None of these are you?" sheet.
- `02`: after joining, open the group right away with the real member list. Expenses show placeholder rows until loaded.
- `04` loading, `06` expenses failed (still joined), `07` offline (nothing written), `08` expired link, `09` Claim a name.
- Wire the UI to the new `previewInvite` / `inviteClaimPreview` / `confirmInvite` APIs. `JoinRoute` still calls the old
  `joinByToken`. The server RPCs in `supabase/rollouts/20261221_*` must be live before this ships (owner applies them).

## 2. Sign in (`signin/`, worktree `codex/dec21-auth-loading`)

- `10`: "Continue with email / Google / Apple". Remove the "New here? This also creates your account." line (`20`).
- Email step: the envelope with the feather seal flies in and lands above "Check your email".
- Six code boxes. "Paste code" and "Resend" sit under Verify. Confirm the hosted OTP length is 6 before
  dropping the 6 to 8 digit support.
- `11` verifying: the envelope is replaced by a ring that spins around the feather. Boxes stay. The button says "Verifying…" with a spinner.
- `12` success: the ring traces a full circle, fills blue, then a white check draws. **Code boxes and buttons
  disappear.** Text: "You're in" / "Opening your groups". Then Home with placeholder rows (`19`).
- Wrong code: title "Let's try again", red line "That code isn't right". The boxes shake once, and typing starts fresh.
- Code boxes are **option B, filled** (`15`, `16`). Boxes are soft grey (`#F6F8FB`) with no border. The current box is
  white with a 2px blue border and a blinking caret. On a wrong code each box turns pale red (`#FFF4F4`) with a soft red
  border (`#F2B8B9`). **Digits stay dark ink**: never red digits on a red fill.
- Do not merge the data layer alone: new Google/Apple accounts are seeded as "You" while navigation still
  skips setup. Ship `accountStatus()` routing together with this UI.

## 3. Group emoji (`emoji/`, worktree `codex/dec21-emoji-picker`)

- `21`: emoji tile on the left with a small blue pencil badge, name field on the right, base currency below.
- Tapping the tile opens a bottom sheet (`22`). From the top: title + close, a **None** button (previews the first
  letter), category chips, then one scrolling list: "Recently used", then each category.
- The list scrolls up and down freely. The chip row scrolls sideways. A chip only jumps the list to its section.
  While scrolling, the chip for the section in view highlights and slides into view.
- Picking an emoji closes the sheet. Tapping outside or the X closes it without changes.
- Your own emoji (`23`): the dashed + tile at the end of Recently used, and "Not here? Type your own" at the
  bottom, open a view with the phone's emoji keyboard. The picked emoji goes into Recently used.
- Recently used keeps fixed slots: a new emoji replaces the one used longest ago, in the same slot
  (use `EmojiDraft`; the picker must recompute from the draft, not the saved deck).
- `24`: with None, the tile shows the group name's first letter.

## 4. Expense editor (`expense/`, worktree `codex/dec21-mobile-expense-editor`)

- `25`, `26`: "Who's splitting?" sheet. Type a name, press Add, repeat. New people land at the top and the field stays
  focused. The header button says just "Done" (no count). `27`: an existing name offers that person, or "A different Steve".
- `28`: category is one column with full names and Clear at the top.
- `29` to `31`: the one-time bill uses the same list as a full page. "Who paid?" adding a payer also adds them to the split.
- `32` to `35` items: no subtitle under "Items". "Prices in KES" is dark text. Rows read like a receipt
  (`3×`, name, total, and "x each" when the quantity is over 1). Tapping a row opens one editor at a time: quantity stepper, Each and
  Total fields (the one you typed is highlighted). Six-figure KES and no-decimal JPY must fit with every digit visible.
- `36` to `39` assigning:
  - **One serving:** tapping the item expands people chips under it. Tap everyone who had it (several = split).
    Tapping another item collapses it. No sheet, no Done.
  - **Several servings:** opens the servings sheet, starting on the first empty serving. It moves to the next one after each pick.
    Prices sit in the heading. **Done and tapping outside both save.**
  - Long names wrap. Prices never wrap.
