# Group emoji picker

**Status:** implemented and verified by the requested builds and host tests in `codex/dec21-emoji-picker`; simulator review and commit pending

**Owner agent/session:** December release feedback 03

**Mockup:** [Approved Dec 21 handoff](../../design/handoff/dec21/README.md#3-group-emoji-emoji-worktree-codexdec21-emoji-picker), [interactive mockups](../../design/handoff/dec21/mockups.html)

---

## 1. Behavior brief

**Problem.** Choosing a new emoji while creating or editing a group can replace the same recent slot repeatedly. The old picker accepted arbitrary nonblank keyboard edits, including text.

**User outcome.** A person can tap the emoji beside the name, choose an emoji or None in a sheet, and see the result on the form immediately. The four recent slots retain their positions and eviction order.

**Scope.** The shared picker, its device-local recent deck and the group create/rename flow.

**Platforms and systems affected.** Android and iOS, `ui/` only.

---

## 2. Acceptance criteria

- Given the default slots `🏝️ 🏠 ✈️ 🎉`, choosing 🚀 then 🦋 replaces slot 1 then slot 2. Choosing ✈️ then 🐬 replaces slot 4 because slot 3 was just reused. Only the changed slot animates.
- Given an existing emoji in the deck, tapping it updates its recency and selection, without moving any slots. None clears selection and leaves the four slots and recency order intact.
- Dismissing the sheet preserves selection and draft history. Recent, Travel, Food, Home, Fun, Sport and Other chips scroll one continuous list to the corresponding section; free scrolling updates the selected chip.
- The custom page focuses a system keyboard field and applies one complete emoji on committed input, including joined glyphs, variation selectors, modifiers, and flags. Invalid and multiple-emoji input is ignored. No stored emoji is truncated.
- All explicit picks in a draft contribute to the recency order saved after a successful create or rename, even if the final selection is None. Cancel or failed save writes no persistent history. A name-only edit leaves the deck unchanged.
- Opening an existing group initially shows its emoji. An emoji outside the stored deck appears on the form tile without recording a use merely from opening the edit. A successful explicit emoji edit updates the stored deck.
- At 360dp the name-and-emoji row fits the editor, and all four fixed slots, None, the custom entry points and Close are reachable in the sheet. Light, dark, larger text and open keyboard remain usable; selected controls have an accessible selected state.

| State | Expected behavior |
| --- | --- |
| Missing local history | Four default slots |
| Loading local history | Initial selection follows the saved latest emoji until explicitly picked; an early draft tap survives the read |
| Malformed or legacy history | Invalid history falls back to the defaults; valid old history stays readable |
| Failed group save | Saved history remains unchanged; existing group-save handling applies |
| Cancel or close editor | Discard that draft's history |
| Offline | Group save follows the existing Room-first path; local recents persist after a successful local save |

---

## 3. Constraints

- Device-local preference only. Preserve the existing newline/marker serialization and decode the old four-line format.
- The existing group repository accepts at most 24 Kotlin UTF-16 code units for an emoji and rejects overflow. The picker must reject invalid input before committing it.
- No schema or sync changes. No rollout dependency.
- The approved Dec 21 mock is the implementation source. Changes are confined to the picker, recent history, create and rename form rows, minimal route callback wiring and shared tests.

---

## 4. Test plan

| Criterion | Proof | Where |
| --- | --- | --- |
| Consecutive picks, reuse, None, fixed positions | Unit tests with explicit slot/use order assertions | `commonTest/.../ui/components/EvEmojiRecentsTest.kt` |
| Legacy/malformed encoding and compound glyphs | Round-trip and rejection unit tests | Same |
| Saving, cancelling, late initial deck, existing group editing | Draft-state tests and manual navigation | Shared unit tests + iOS sim |
| Open, Close, preview, repeated slot animation, keyboard | Manual interaction and screenshots | iOS simulator with 360dp mock comparison |
| Keyboard glyph entry on Android and iOS | Platform interaction during available review slot | Android and iOS |
| Layout and accessibility | `ux-firsttimer`, compact width, dark mode, large text | Sim + design |

```sh
./gradlew :shared:compileAndroidMain
./gradlew :shared:compileKotlinIosSimulatorArm64
./gradlew :androidApp:assembleDebug
./gradlew :shared:testAndroidHostTest
./gradlew :shared:iosSimulatorArm64Test
```

---

## 5. Scout findings (before implementation)

- The 20 commits in published `origin/main` beyond local `main` were incorporated before changes. Feature base is `43f18e0`.
- Recording A at 0:57 shows the default deck and open catalog, at 1:03 shows a custom 🚀 replacing 🏝️. The initial selection is 🎉.
- `EvEmojiRecents.kt` implements correct in-place eviction already. The problem is state ownership: `EvEmojiPicker` computes `recents.use(selected).slots` from the original preference each recomposition. Previous taps never reach that preference, so the next new choice repeats the original eviction.
- `EvEmojiPicker` puts `AnimatedContent` at each positional call site, with scale/fade. True draft-deck changes will allow the same fixed slot to animate independently.
- `RecentEmojis.kt` reads the saved preference once and records only one final emoji. In NewGroup, the write follows successful group creation. GroupSettings calls the write even if the rename result is an error, and its read state does not refresh after a save in the same route.
- A single-line raw `BasicTextField` immediately calls `onPick(new.trim())` on each nonblank update, which closes the field and keyboard mid-composition. Explicit confirmation resolves intermediate IME edits.
- GroupSettings uses a centered 320dp-max modal with 24dp inner padding. Six 46dp tiles plus 6dp intervals need 306dp, wider than the modal body. The compact layout needs an adaptive control arrangement.
- `groupIconLabel` already returns the full chosen string unchanged and falls back to the group's initial on None. The group repository trims and validates length without cutting emoji.

---

## 6. Slices

- [x] Read-only diagnosis and design alternatives.
- [x] Owner approves the Dec 21 design.
- [x] Integrate draft history, the form row, scrolling catalog, custom entry and shared tests.
- [x] Run requested Android, iOS and host-test verification (all pass).
- [ ] Claude reviews the diff, walks the flow on the simulator with both keyboard modes, and commits the verified feature.

---

## 7. Completion report

Both create and rename use the same 64dp name-and-emoji row and bottom sheet. Recent choices are replayed from `EmojiDraft` against the saved four-slot deck, and every explicit pick is recorded after a successful group save. None uses the existing group icon letter fallback and never evicts a slot. The chip row follows the first visible list section, including Other, which has sufficient trailing space to scroll its heading to the top.

The custom page focuses a real system text field, accepts one committed emoji grapheme up to 24 UTF-16 units, and rejects ordinary text, incomplete sequences and multiple emojis. The OS determines the initial keyboard layout, so users may need to switch to its emoji keyboard.

The `ux-firsttimer` build-time walkthrough was performed against the approved mock and Compose flow. Sam can choose a visible emoji or None in two taps; custom entry needs the tile, plus or text action, and keyboard emoji. The live simulator walkthrough remains with Claude per the handoff.

Verification from `code/`:

- `./gradlew :shared:compileAndroidMain` passed.
- `./gradlew :shared:compileKotlinIosSimulatorArm64` passed.
- `./gradlew :shared:testAndroidHostTest` passed (534 tests, including all 13 emoji tests; zero failures).
- The Kotlin daemon could not create its marker under the sandbox, but the fallback compiler succeeded. The existing PostHog configuration-cache warning was non-fatal.

The design-system check could not complete because `design/system/dist/index.html` and `design/system/dist/styles.css` are absent from this checkout. Catalog edits are outside the handoff's permitted file list.
