# Brief: make receipt scanning faster in Evenly

Written 2026-12-29. Self-contained, so it can be pasted into a new session.

## The task

Find the changes that cut the wait between picking a receipt photo and seeing the filled-in items, for the common case.
Rank them by time saved for a typical scan, and give each one its effort, risk, cost per scan, and how to measure it.
Challenge the current design where it deserves it. Do not write code yet.

**Common case:** one photo of a printed restaurant or bar receipt, 2 to 10 items, often with a service fee, tax, tip or
discount, on Wi-Fi or mobile data. Users so far are in Kenya and the US.

**Where it stands:** 5.6s and 6.9s on the latest two scans (Pixel 11 Pro XL, Nairobi Wi-Fi). The app then holds a success
state for a fixed 0.7s before the editor unlocks.

**Open question for the owner:** no target time has been set. Propose one.

## How a scan works today

Evenly is a Kotlin Multiplatform app (Android and iOS) with a Supabase backend.

1. **Pick.** The person picks a photo. Nothing is sent before this.
2. **Shrink, on the phone.** Longest edge 2048px, re-encoded as JPEG. PDFs pass through unchanged. 2048 rather than 1600
   was chosen to keep faint thermal print readable.
3. **Upload.** One multipart request to the `extract-receipt` edge function with `mode: "both"`. The local copy is written
   alongside it.
4. **Server checks.** Identify the user (`auth.getUser()`), then the hourly limit and group membership together, then insert
   a log row. That is three database or auth round trips in a row. In `mode: "both"` each of the two reads does all of them
   separately. The AI starts only after they finish.
5. **Two AI reads at once,** from the same photo:
   - **Quick read:** `claude-haiku-5-5`, thinking off, low effort. Merchant, category, date, total. About 275 output tokens.
   - **Itemized read:** `claude-sonnet-5`, thinking off, low effort. Every item and every line of the totals block, through
     a forced tool call. About 460 to 700 output tokens and 5,800 to 6,400 input tokens.
6. **Check the maths, in code.** Items plus tax, fees and tip, minus discounts, must match the printed total within 2 cents.
   Three repairs run first: a subtotal filed as a charge, tax already inside the prices, and a line recorded twice.
7. **Second AI, only if the check fails:** `claude-opus-5`, adaptive thinking, medium effort. It starts from the photo again
   and is not told what was wrong.
8. **Reply.** The server streams one JSON line per finished read. The items line arrives whole, not item by item.
9. **App.** If the quick read says it is not a restaurant or bar receipt, the app fills in the total only and drops the
   itemized read, which the server has already started paying for. Otherwise it waits for the items. The editor stays locked
   behind a reading card until then.

Neither AI call uses streaming or prompt caching. Newer models exist (`claude-sonnet-5-6`, `claude-opus-5-6`). None has been
tested here, so check current speed, price and behavior in the docs before relying on them.

## Where the time goes

One 5-item receipt with a discount printed twice, before and after the two fixes made on 2026-12-29:

| Step, timed on the phone | Before | After |
|---|---|---|
| Shrink the photo (9.9 MB to 177 KB) | 0.5s | 0.3s |
| Upload, server checks and quick read | 5.2s | 3.1s |
| Further wait for the items | 9.6s | 3.5s |
| **Total** | **15.4s** | **6.9s** |

Inside the 6.9s, comparing phone and server clocks (accurate to about half a second):

- about 0.3s shrinking
- about 1.5s from finishing the shrink to the AI starting (upload plus server checks)
- **4.9s in the itemized read, roughly 70% of the wait**
- the rest returning the answer

The phone's own upload progress is not usable: it reports bytes handed to the system, not bytes that arrived.

AI time across the latest 90 rows of the live scan log (small and mostly the owner's own tests):

| Read | Scans | Median | Range |
|---|---|---|---|
| Quick read | 58 | 1.4s | 0.5 to 2.5s |
| Itemized, accepted first time | 18 | about 3.9s | 3.1 to 4.9s |
| Itemized, needed the second AI | 9 | 14.3s | 10.2 to 21.2s |

(Two more itemized rows were photos that were not receipts, about 1.1s each. Four of the nine slow scans also ran a re-read
step that has since been removed.)

### Why the second AI was needed

It ran on 9 of the 27 completed itemized scans of real receipts, from five different receipts:

| Cause | Scans | Now |
|---|---|---|
| Subtotal filed as a charge | 3 | Repaired in code |
| Tax already in the prices (Kenya) | 3 | Repaired in code. The grocery receipt among them has not been re-run |
| Discount printed twice | 2 | Repaired in code, confirmed on a real scan |
| Total short by $6.93 on a 3-item receipt | 1 | Unexplained |

So the slow path should be rarer now, but only two scans have run since the last fix. The first AI's rejected read is now
saved in `receipt_scan_log.raw_draft.rejected_draft`.

### iPhone

Real iPhone scans that returned items took 7 to 34s on older builds (17.1s and 21.2s on 2026-12-29). In the 21.2s one the
itemized read took only 3.9s, so most of the wait was outside the AI. The old app uploaded the photo twice, as larger
base64 text. That is fixed, but **no iPhone scan has been timed on the new build.** A simulator upload was 657 KB against
177 KB on the Pixel. They were different photos, so compare the two platforms' JPEG output on the same one.

## Already done

- One upload instead of two, sent as raw bytes instead of base64.
- Both reads start together. The itemized read does not wait for the quick one.
- The same-model re-read after a failed check was removed (about 4s each time, rarely helped).
- Log updates and analytics are written after the reply.
- The function runs in `us-east-1` beside the database, instead of near the caller (Mumbai for Nairobi). Signed-out test
  requests: typically 1.6s against 1.8s, five each.

**Release state:** the server changes are live. The region change is on the local branch `fix/scan-region-and-repeats`, not
merged. One-upload is merged but not in a released app.

## Rules any proposal must keep

- **The AI never does arithmetic.** It copies printed digits and code adds them up. Two real bugs came from breaking this.
- **Never check the AI against itself.** The check must use the total printed on the receipt.
- **Wrong amounts are worse than slow ones.** These become what friends owe each other. Unverified drafts carry a warning.
- **Database checks fail closed** before any paid AI call: signed-in user, group member, 20 scans an hour.
- **Old app versions must keep working** against the live server, including the plain JSON request.
- **Consent:** no photo goes to the AI unless the person has allowed it (`docs/features/ai-receipt-consent.md`).
- Typed fields are never overwritten by a scan. Android and iOS must both work.
- Cost today is about 2.5 cents for a normal scan and 6 to 7 cents when the second AI runs. A trade-off is fine if stated.

## Ideas to test, not conclusions

None of these has been measured.

1. **Show items as they are read.** Stream the itemized read through to the app. Total time stays the same, but the first
   items could appear much sooner. What should the screen do if the final check then fails?
2. **Open the editor after the quick read.** The total and merchant are ready in about 3.4s. Could people start picking who
   is splitting while the items load?
3. **A faster first read.** Newer Sonnet, or Haiku for items, using the maths check to catch mistakes.
4. **Fewer output tokens.** Time appears to grow with output length. Shorter field names, or dropping fields the quick read
   already returns.
5. **Run server checks alongside the AI,** or once per request instead of twice. What would it cost if a check then fails?
   Could the login token be verified without a network call?
6. **Start before the person confirms.** Prepare the photo or warm the connection when the picker opens, within consent.
7. **Smaller images.** Does 1600px, or cropping to the receipt, lose accuracy on faint print?
8. **A better second try.** Tell the second AI which numbers did not add up, or show the unverified draft at once and correct
   it when the second read lands.
9. **Text recognition on the phone** (ML Kit, Apple Vision), alone or to help the AI. Check rotated and faded receipts.
10. **Remove or shorten the fixed 0.7s success pause.**

## How to measure

- **On the phone:** PostHog `scan_completed` has `read_ms` (result ready) and `editable_ms` (editor unlocked).
- **On the server:** `receipt_scan_log` has `duration_ms`, `tiers_used`, tokens, cost, `verified` and `raw_draft`.
  `duration_ms` starts after the server checks, so it hides them.
- **Model tests:** `tools/receipt-ocr-lab` runs real photos through any model with the live prompt and schema. It needs its
  own API key.
- **Step by step:** `ScanTiming.kt` in this worktree prints `SCAN +<ms> <step>` in debug builds. It is not committed.
- **Missing:** a fixed set of receipts with known answers. Without one, a faster model or smaller image cannot be shown to
  be as accurate. Include faded, long, rotated, discounted, tipped, Kenyan and multi-page receipts.

## Where the code is

Server, in `supabase/functions/extract-receipt/`: `index.ts` (checks, models, second AI), `combined.ts` (upload and
streaming), `contract.ts` (itemized prompt and schema), `summary.ts` (quick read), `billMath.ts` (maths and repairs).

App, in `code/shared/src/commonMain/kotlin/app/splitevenly/`: `ui/navigation/ReceiptQuickRead.kt` (the flow and the 0.7s
pause), `data/remote/supabase/ReceiptOcrHttp.kt` (shrink, upload, reading the reply), `domain/receipt/ReceiptOcr.kt`
(which receipts get itemized). The phone-side JPEG code is `ImageProcessor.android.kt` and `ImageProcessor.ios.kt`.

Read the nearest `AGENTS.md` before proposing changes in an area.
