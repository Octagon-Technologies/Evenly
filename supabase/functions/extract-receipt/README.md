# `extract-receipt` — receipt OCR for "Split the bill"

Turns a receipt photo into a structured, **editable** draft of a bill (line items + tax / gratuity /
tip / discount / other charges) by asking Claude vision for forced structured output. It produces a *first draft only* —
the client always lands the user on the editable item list to confirm before any money is computed, and
reconciles `Σ items + extras` against the receipt's printed total so a misread is flagged, never trusted.

## Configure (inert until set)

```bash
supabase secrets set ANTHROPIC_API_KEY=sk-ant-...
supabase functions deploy extract-receipt
```

Without the secret the function returns `200 { "configured": false }`, so the client cleanly falls back
to manual entry instead of surfacing an error.

## Request

```
POST  { "files": [{ "data": "<base64>", "mediaType": "image/jpeg" | "application/pdf" }, …] }  # the client path
  or  { "imageBase64": "<base64>", "mediaType": "image/jpeg" }   # single image inline (legacy)
  or  { "storagePath": "receipts/<path>.jpg" }                   # already uploaded to the bucket
```

`files` may mix photos and PDFs (up to 8), read together as **one** bill. The app sends its first read as
`multipart/form-data` (raw `files` parts, `groupId`, `mode`), which is a third smaller than base64 in JSON.
`mode: "summary"` is the quick read. `mode: "both"`
runs it and the itemized read from one upload and streams `{ part, status, body }` lines (`combined.ts`), each
as soon as it is ready (see "First draft" below). An optional `groupId` attributes
the scan for cost-per-group reporting.

Send the **signed-in user's access token** as `Authorization: Bearer`, with the anon key in the `apikey`
header. The function 401s without a resolvable user: the per-user rate limit is keyed to `auth.uid()`, and
an anon-key-only caller used to bypass it entirely on a paid endpoint.

## Response

```jsonc
{
  "configured": true,
  "verified": true,          // false if no tier's draft reconciled — show a "please check" notice
  "scanId": "…",             // this scan's receipt_scan_log row
  "receipt": {
    "currency": "USD",
    "items": [{ "label": "Bacon Avocado Burger", "quantity": 1, "line_total_subunits": 2274 }],
    "tax_subunits": 632,
    "gratuity_subunits": 374,
    "tip_subunits": 0,
    "discount_subunits": 1424,
    "other_charges_subunits": 0,
    "detected_total_subunits": 10350,
    "merchant_name": "Tom's Watch Bar",
    "venue_kind": "restaurant",
    "printed_time": "20:05",
    "printed_date": "2026-11-20"
  }
}
```

Or, when the model is confident the photo isn't a receipt at all (a selfie, a ride-share summary, an
unrelated app screenshot):

```jsonc
{ "configured": true, "noReceipt": true }
```

All amounts are integer **minor units** (cents) to match the app's subunit convention — no floating-point
money crosses the wire. **The client's wire shape is unchanged by the 2026-08-08 rewrite**: `summary` is an
extraction detail the app never sees, flattened into the five extras by `clientReceipt()`.

`other_charges_subunits` carries a printed charge that is none of the other four: a delivery fee, bottle
deposit, bag fee, or card surcharge. It splits proportionally like tax, end to end (server column, Room
entity, both money engines, the bill editor). It briefly had no slot and was folded into gratuity, which
kept the total honest and mislabelled the row the user saw.

`merchant_name`, `venue_kind` (`restaurant | cafe | bar | grocery | shop | other`) and `printed_time` (24-hour
`HH:MM`) are read off the receipt header and are each `null` when not printed or malformed. They exist only so
the app can suggest a bill name ("Dinner at Tom's Watch Bar"); the wording is a fixed table in the app
(`domain/receipt/ReceiptTitle.kt`), not model output. All three are optional on the wire, so an app older than
them ignores them and an app newer than the deployed function just gets no suggestion.

`printed_date` (`YYYY-MM-DD`, also in the quick read) dates the bill. The model resolves day/month order by the
receipt's country; the function only drops strings that aren't a real calendar date. Whether to believe it is the
app's call (`domain/expense/ExpenseDate.kt` `trustedReceiptDate`): a future date or one more than 60 days back is
ignored and the bill keeps today. Optional on the wire like the fields above.

## Quick read (`mode: "summary"`)

"Split one amount" sends the same request with `"mode": "summary"` and gets back what the expense *was*,
not its items: one Haiku 5.5 pass (thinking off, effort low), no verify turn, no escalation. It reads a
printed receipt **or a screenshot of a bank, card or payment-app transaction**, and cleans card descriptors
("UBER *TRIP" is "Uber"). Same auth, membership check, rate limit and `receipt_scan_log` row as a full scan
(`tiers_used: ["summary"]`). Contract and normalizer: `summary.ts`, tests: `summary.test.ts`.

```jsonc
{
  "configured": true,
  "scanId": "…",
  "summary": {
    "source": "card_transaction",     // receipt | card_transaction | invoice | payment_app | other
    "merchant_name": "Uber",
    "expense_kind": "ride",           // restaurant … utility, health, other (see EXPENSE_KINDS)
    "category": "transport",          // a built-in category key, or null
    "printed_time": "07:42",
    "printed_date": "2026-11-20",
    "total_subunits": 2417,           // the printed total, converted by parseAmountSubunits; 0 if unread
    "currency": "USD",
    "short_title": null               // used by the app only where its own title table has no wording
  }
}
```

A non-expense image, or a reading with no payee, kind, total or title, comes back as `{ noReceipt: true }`.
The app treats every non-success the same way: the receipt stays attached and the user types the details.

## First draft (`mode: "both"`)

Three reads of the photo start together: the quick read, a **first draft** of the items by Haiku 5.5, and the full
itemized read. One photo is checked, counted against the hourly limit and logged once.

The reply can then carry one extra line before `items`, `{ "part": "draft", … }`, with the same body as `items`:

- **The first draft**, `verified: true`, only when its items add up to the printed total. One that doesn't is dropped.
- Otherwise **the primary tier's draft**, `verified: false`, when it didn't add up and the stronger model is about to run.

**`items` always has the last word.** The app shows a `draft` as unconfirmed, holds Save until `items` arrives, and
then applies whatever differs (`ui/screen/bill/ScanCheck.kt`). An app older than the line skips it.

The item reads here use `ITEMS_TOOL`, which leaves out the header the quick read is already reading; `clientReceipt`
fills it back in, so the body keeps its shape. If the quick read fails, those four fields are null.

`raw_draft` on the scan's row also keeps `quick_read`, `first_draft` and `first_draft_result`: `confirmed`, `changed`
(the full read charged something else) or `not_shown`. **Watch `changed`**: it is how often a first draft that added up
was still wrong. `tiers_used` lists the itemized tiers only, so more than one still means an escalation; the token and
cost columns include all three reads.

## The model transcribes. Code computes. No exceptions.

**No field in the `record_receipt` schema holds a value the model has to work out, and the prompt contains
no instruction to add, check, or balance anything.** Amounts are the digits as printed — the string
`"22.74"`, not the integer `2274`. Every sum, difference, and comparison happens in `billMath.ts`, in
integer arithmetic, over figures the model only copied.

This is not a style preference. Two production defects on 2026-08-08, one receipt, one cause:

1. `line_total_subunits: integer` made the model do the dollars→cents rescale. It did it by keeping the
   printed number's integer part and appending two zeros — `$22.74 → 2200`, `$3.74 → 300` — so a $103.50
   restaurant bill reached the editor as **$94.00** with every cent discarded.
2. `subtotal_subunits` was described as "must equal the sum of every `line_total_subunits` above". That
   made the reconciliation gate **self-referential** — the model summed its own misreadings and matched
   itself, so the wrong bill shipped as `verified: true` — and on a receipt printing both a pre- and a
   post-discount subtotal it was an instruction with no correct answer, which is why `Tax 6.32`, the one
   charge printed below the second subtotal, came back as 0.

There is no `subtotal` field now. The model lists every line of the totals block as printed, in order,
with its label, and tags each with what it is. Reading a line is transcription; saying it is a tax line is
classification; neither is arithmetic.

The same goes for a line priced per unit. "2@ 0.99" is a count and a unit price, not a line total, so the
item carries `unit_price` ("0.99") and no `line_total`, and `normalizeReceipt` multiplies it by the quantity.
A printed line total always wins over a unit price. Before this slot existed (Round1 receipt, 2026-12-05),
every pass recorded 0.99 as each line's total and the scan failed reconciliation. The client's wire shape is
unchanged: it still receives `line_total_subunits`.

> **Never add a gate whose two sides both come from the model.** It cannot fail, and it will read like
> safety in the diff.

## When the sum misses: relabel or escalate, never re-read

`computeBill` runs on every scan. If our sum disagrees with the printed grand total, there is **no re-read**
by the same model (removed 2026-12-11: of 13 scans that got one, 3, all one receipt, were rescued and 10
escalated anyway, so it mostly added ~4s to every slow scan; the escalation tier's re-read never rescued
one). Instead:

- **A subtotal filed as a charge is relabeled in code** (`relabelDoubleCountedSubtotals`). It fires only
  when the gap equals our sum of the item lines *and* some additive summary lines (`other`, `gratuity`,
  `tip`) add up to that same item sum. Three separately transcribed figures agree, so this is not the model
  checked against itself. It never changes an amount, an item, a tax or a discount. PostHog sees it as
  `subtotal_relabeled: true`.
- **A charge or discount recorded twice counts once** (`relabelRepeatedLines`), when dropping the repeat lands on the
  printed total. A comp is often printed under its dish and again as "Discount Total".
- **A first draft that failed to add up is kept** as `raw_draft.rejected_draft` when a later tier answers.
- **Tax already inside the prices is marked `included`** (`relabelIncludedTaxes`). Kenyan, UK and EU receipts
  print the VAT as information. It fires only when the items reach the printed total without the tax lines
  (plus any restated taxable amount), never for USD or CAD, and never when a payment matches the taxed amount.
  PostHog sees it as `tax_included: true`. Without it these receipts always escalated and reached the user
  with the VAT added on top.
- **Any other gap escalates** straight to the escalation tier.

The math is deliberately **not** a tool the model can choose to call: that would put "does the arithmetic
happen at all" in the model's hands.

## Gates

A draft is trusted only if all three hold (`isValidDraft`):

- **Has amounts** — at least one priced line. A draft of real dish names at 0.00 each is a failed read
  wearing a success costume, and is reported as unreadable rather than handed back.
- **Not degenerate** — catches a model lumping the whole bill into one generic line (empty items, a
  whole-label match on "Receipt"/"Total", or a single item with no extras equal to the total — that
  reconciles perfectly and is useless, so it needs its own check).
- **Reconciles** — our `Σ items + tax + gratuity + tip + other − discount` is within 2¢ of the **printed**
  grand total. One branch, on purpose.

A `max_tokens` stop is a failed pass and its draft is discarded, never kept as the fallback. A tier
reporting `is_receipt: false` ends everything immediately — no further paid calls. If both tiers are
exhausted (or the escalation breaker trips) without a reconciling draft, the response carries the best
guess with `verified: false` — never silently trusted, always editable client-side.

## Tests

```bash
node --experimental-strip-types --test "supabase/functions/extract-receipt/*.test.ts"
```

`amount` and `billMath` carry the receipt that regressed as a regression vector: `amount.test.ts` pins the cents,
`billMath.test.ts` pins that the truncated draft now fails reconciliation instead of passing as verified.

## Files

| File               | What                                                                        |
| ------------------ | --------------------------------------------------------------------------- |
| `index.ts`         | HTTP handler, auth + rate limit, tier loop, gates, cost ledger               |
| `contract.ts`      | The tool schema and prompt (transcription only), printed digits → subunits   |
| `amount.ts`        | `parseAmountSubunits` — printed money text → integer minor units             |
| `billMath.ts`      | **All arithmetic**: sums, the reconciliation, the subtotal relabel           |
| `combined.ts`      | `mode: "both"`: one upload, several reads, streamed                          |
| `timing.ts`        | Per-attempt latency → PostHog props on `scan_model_completed`               |
| `*.test.ts`        | Regression vectors; `index.test.ts` runs the whole handler                   |
| `handlerHarness.ts` | Runs `index.ts` under Node with a stubbed database. Not deployed            |
| the scan ledger    | `receipt_scan_log` also stores `raw_draft`, `residual_subunits`, `verified` |

`tools/receipt-ocr-lab` **imports `contract.ts` and `billMath.ts` directly** rather than keeping a copy, so
what you test there is what the deployed function sends. It used to keep a copy, and by the time it
mattered the copy was three changes stale.

## Latency in PostHog

Every scan's `scan_model_completed` event carries how long each model call took, so slow escalations
are a PostHog insight rather than a log dig:

| Property                       | Meaning                                                                    |
| ------------------------------ | -------------------------------------------------------------------------- |
| `primary_latency_ms`           | The first model's first read                                               |
| `primary_verify_latency_ms`    | Its re-read. Absent since 2026-12-11, when the re-read was removed         |
| `escalation_started_after_ms`  | Scan start → the second model's call starting (the wait before it began)   |
| `escalation_latency_ms`        | The second model's read                                                    |
| `escalation_reason`            | Why the first tier handed off: `unreconciled`, `truncated`, `no_output`, `error` |
| `escalated`, `model_time_ms`   | Whether a second model ran; the sum of every call's latency                |
| `subtotal_relabeled`           | A subtotal filed as a charge was fixed in code, saving the escalation      |
| `tax_included`                 | The prices already included the tax, saving the escalation                  |
| `summary_latency_ms`           | The quick read (`mode: "summary"`)                                         |
| `draft_latency_ms`             | The first draft (`mode: "both"`)                                           |
| `first_draft_result`           | `confirmed`, `changed` or `not_shown` (see "First draft")                  |
| `attempts`                     | The full sequence: tier, model, phase, start offset, latency, ok           |

The app's `scan_failed` carries `reason` (`timeout`, `network`, `server_<status>`). A `timeout` there
next to an `ok` `scan_model_completed` for the same person is a scan the server finished but the phone
never received.

## Cost guardrails

- **Per-user rate limit** (existing): 20 scans/hour, enforced via `receipt_scan_log`, keyed to the
  caller's own JWT.
- **Org-wide escalation circuit breaker**: `receipt_opus_escalations` caps escalation-tier calls across
  **all** users to `OPUS_DAILY_CAP` (env var, default 200) in a rolling 24h window. Once tripped, the loop
  stops before Opus and returns the primary tier's draft with `verified: false` rather than spending on
  the priciest tier. Fails closed: if the breaker check itself errors, Opus is skipped.
- **Per-scan cost ledger**: every scan completes its `receipt_scan_log` row with `outcome`, `tiers_used`,
  token counts, `cost_micros`, and `duration_ms`. That ledger is how the cents defect was confirmed to
  have passed the gates on one tier with `outcome = "ok"`.
