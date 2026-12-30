// The record_receipt contract: the tool schema, the prompt, and the printed-digits -> subunits
// normalization. Split out of index.ts (2026-08-08) so `tools/receipt-ocr-lab` imports the SAME schema and
// prompt the deployed function uses instead of keeping a copy. Its README always claimed the two mirrored
// each other; they had in fact drifted three changes apart, which makes the lab's results a stand-in for
// nothing. Keep this module free of `Deno.*` and of network calls so a plain Node process can import it.
//
// ────────────────────────────────────────────────────────────────────────────────────────────────
// THE MODEL DOES NO ARITHMETIC. NONE. This is the governing constraint of this file.
// ────────────────────────────────────────────────────────────────────────────────────────────────
//
// It transcribes what is printed. Every sum, difference, conversion, and cross-check happens in
// `billMath.ts` in integer arithmetic. The schema below contains no field whose value must be *computed*,
// and the prompt contains no instruction to add, check, or balance anything.
//
// Two production defects, one receipt (2026-08-08), both caused by asking a model to compute:
//
//   1. `line_total_subunits: integer` made the model do the dollars->cents rescale. It did it by keeping
//      the printed number's integer part and appending two zeros ($22.74 -> 2200), so a $103.50 bill
//      reached the editor as $94.00 with every cent discarded.
//
//   2. `subtotal_subunits` was described as "must equal the sum of every line_total_subunits above. If no
//      subtotal is printed, sum the lines yourself." That is a field whose value is an arithmetic result,
//      and it had two consequences. It made the reconciliation gate self-referential (the model summed its
//      own misreadings and matched itself, so a $9.50-short bill passed as `verified: true`). And on a
//      receipt that prints BOTH a pre-discount subtotal and a post-discount one, that description names
//      two different numbers — an unresolvable instruction. The model anchored on the pre-discount region,
//      and `Tax 6.32`, the one charge printed BELOW the other subtotal line, was dropped to 0.
//
// So there is no `subtotal` field here any more, and no per-kind amount slots at all. The model lists the
// lines in the totals block **as printed, in order, with their printed labels**, and tags each with what
// it is. Transcribing "Tax" and "6.32" off a line is reading. Deciding that Tax belongs in the tax bucket
// is classification. Neither is arithmetic. Which of two printed subtotals is "the" subtotal is a question
// we no longer ask, because we no longer need an answer: `billMath.ts` reconciles against the grand total.

import { parseAmountSubunits } from "./amount.ts";

export interface ReceiptItem {
  label: string;
  quantity: number;
  line_total_subunits: number;
}

/** One line from the receipt's totals block, in subunits, keeping the label as printed for diagnostics. */
export interface SummaryLine {
  label: string;
  kind: SummaryKind;
  amount_subunits: number;
}

export type SummaryKind =
  | "subtotal"
  | "tax"
  | "gratuity"
  | "tip"
  | "discount"
  | "total"
  | "payment"
  | "other"
  /** Never reported by the model: set by `relabelIncludedTaxes` for a charge already inside the prices. */
  | "included";

/** A transcribed receipt, converted to subunits. Nothing here is summed — see `billMath.ts`. */
export interface Receipt {
  currency: string;
  items: ReceiptItem[];
  summary: SummaryLine[];
  is_receipt: boolean;
  /** Who and when, read off the header. Only used to suggest the bill's name; null when not printed. */
  merchant_name?: string | null;
  venue_kind?: VenueKind | null;
  /** 24-hour "HH:MM" as printed, or null. */
  printed_time?: string | null;
  /** "YYYY-MM-DD" as printed, or null. The app decides whether to believe it (future or too old is dropped). */
  printed_date?: string | null;
}

export type VenueKind = "restaurant" | "cafe" | "bar" | "grocery" | "shop" | "other";

/** The part of a [Receipt] that is about the place, not the money. */
export type Header = Pick<Receipt, "merchant_name" | "venue_kind" | "printed_time" | "printed_date">;

/** What the model emits: every amount is the digits AS PRINTED ("22.74"), never a converted integer. */
export interface RawReceiptItem {
  label: string;
  quantity: number;
  line_total?: string;
  /** Set only when the line prints a per-unit price ("2@ 0.99"); code multiplies it by quantity. */
  unit_price?: string;
}

export interface RawSummaryLine {
  label: string;
  kind: string;
  amount: string;
}

export interface RawReceipt {
  currency: string;
  items: RawReceiptItem[];
  summary: RawSummaryLine[];
  is_receipt: boolean;
  merchant_name?: string;
  venue_kind?: string;
  printed_time?: string;
  printed_date?: string;
}

const AMOUNT_DESC =
  " Copy the digits EXACTLY as printed, including the cents, e.g. \"22.74\". Do not round, truncate, " +
  "rescale, or compute this number in any way. Digits and one decimal point only — no currency symbol, " +
  "no sign, no thousands separators.";

const AMOUNT_FIELD = { type: "string", pattern: "^[0-9]+([.][0-9]{1,3})?$" } as const;

export const RECEIPT_TOOL = {
  name: "record_receipt",
  description:
    "Transcribe the contents of a receipt. This records what is printed; it performs no calculation.",
  input_schema: {
    type: "object",
    properties: {
      is_receipt: {
        type: "boolean",
        description:
          "true only if this image is genuinely an itemized purchase receipt or invoice with line items " +
          "and a total. false for anything else — a photo of a person, a screenshot of an unrelated app, " +
          "a ride-share trip summary, a random photo, or any document with no itemized purchase charges. " +
          "If false, leave items and summary empty — do not invent a plausible-looking receipt.",
      },
      currency: { type: "string", description: "ISO 4217 code, e.g. USD, EUR, KES. Best guess from symbols/locale." },
      merchant_name: {
        type: "string",
        description:
          "The business name as printed in the receipt header, e.g. \"Tavolo\" or \"Westgate Mall Carrefour\". " +
          "Leave empty if no business name is printed. Do not include the address or a branch number.",
      },
      venue_kind: {
        type: "string",
        enum: ["restaurant", "cafe", "bar", "grocery", "shop", "other"],
        description:
          "What kind of place this receipt is from, judged from the business name and the items. " +
          "'restaurant' a sit-down or takeaway meal. 'cafe' coffee shop or bakery. 'bar' pub, bar or club. " +
          "'grocery' supermarket or grocery store. 'shop' any other retail. 'other' anything else.",
      },
      printed_time: {
        type: "string",
        description:
          "The time of the transaction as printed, converted to 24-hour HH:MM (\"8:05 PM\" -> \"20:05\"). " +
          "Leave empty if no time is printed. Never guess a time that is not printed.",
      },
      printed_date: {
        type: "string",
        description:
          "The date of the transaction as printed, as YYYY-MM-DD. When day and month could be either way round " +
          "(04/03/26), read it the way the receipt's country writes dates: day first everywhere except the US. " +
          "A two-digit year is 20xx. Leave empty if no date is printed. Never guess a date that is not printed.",
      },
      items: {
        type: "array",
        description:
          "Every ordered line, in the order printed. A line reading '3 Strawberry Mint Sparkler  $38.22' " +
          "is one entry: quantity 3, line_total \"38.22\". Do not divide 38.22 by 3 — record the printed " +
          "figure. Some receipts print a count and a PER-UNIT price instead of a line total: '2@ 0.99', " +
          "'4 x 1.50', '3 @ 2.00 ea'. That figure is not a line total, so put it in unit_price (\"0.99\") with " +
          "quantity 2, and leave line_total out — do not multiply it yourself. When a line prints both a unit " +
          "price and a line total, record both. If a line has no price printed beside it, it is a modifier of the line above (a topping, " +
          "'NO Cheddar Cheese', 'Flour Tortilla'), not an item of its own; leave it out. A line whose price " +
          "is NEGATIVE is never an item, however it is positioned: it is a discount or comp and belongs in " +
          "`summary`.",
        items: {
          type: "object",
          properties: {
            label: { type: "string", description: "The item name as printed." },
            quantity: { type: "integer", minimum: 1, description: "The count printed on the line; 1 if none is printed." },
            line_total: {
              ...AMOUNT_FIELD,
              description: "The line's total price as printed. Omit when only a per-unit price is printed." + AMOUNT_DESC,
            },
            unit_price: {
              ...AMOUNT_FIELD,
              description:
                "The price of ONE unit, only when the receipt prints it as such ('2@ 0.99' -> \"0.99\"). " +
                "Omit otherwise." + AMOUNT_DESC,
            },
          },
          required: ["label", "quantity"],
        },
      },
      summary: {
        type: "array",
        description:
          "EVERY line in the receipt's totals block, in the order printed, top to bottom — subtotals, " +
          "discounts, service fees, tax, tip, the grand total, payment lines, all of them. Record each one " +
          "even when several look redundant or contradictory: a receipt may print two different subtotals " +
          "(one before a discount and one after), and both belong here. Do not omit a line because you " +
          "think it is already accounted for elsewhere, and do not add a line that is not printed.\n\n" +
          "Also put here any discount or comp printed with a NEGATIVE amount up among the item lines (a " +
          "'Free App (100%) -14.24' sitting under the dish it comps). Record its amount as a positive " +
          "magnitude with kind 'discount'.\n\n" +
          "RECORD EACH AMOUNT ONCE. Receipts routinely print the same discount twice: once beside the line " +
          "it applies to, and again as a 'Discount Total' below. That is ONE discount that was taken once, " +
          "so it gets ONE entry here, not two. The same goes for a service charge or tax restated in a " +
          "summary block. This is the one place two printed lines collapse to one entry; everything else " +
          "printed gets its own.",
        items: {
          type: "object",
          properties: {
            label: { type: "string", description: "The line's label exactly as printed, e.g. \"Pre-discount Subtotal\", \"Srv Fee (4.00%)\"." },
            kind: {
              type: "string",
              enum: ["subtotal", "tax", "gratuity", "tip", "discount", "total", "payment", "other"],
              description:
                "What this line is. 'subtotal' any running subtotal. 'tax' sales tax/VAT. 'gratuity' an " +
                "automatic service charge or service fee added by the venue. 'tip' a tip the customer " +
                "wrote in. 'discount' any discount, comp, or promotion (record its amount as a positive " +
                "magnitude, dropping the minus sign). 'total' the final amount charged for the order. " +
                "'payment' a line recording how it was paid or what is left to pay (a card charge, " +
                "'Amount Due', change given). 'other' anything else carrying an amount.",
            },
            amount: { ...AMOUNT_FIELD, description: "The amount printed on this line." + AMOUNT_DESC },
          },
          required: ["label", "kind", "amount"],
        },
      },
    },
    // The three header fields below are optional and are reading, not arithmetic: the app turns them into a
    // suggested bill name ("Dinner at Tavolo") when the user has not typed one.
    required: ["is_receipt", "currency", "items", "summary"],
  },
} as const;

/**
 * [RECEIPT_TOOL] without the header, for a scan whose quick read is already reading it. Writing the reply is most
 * of the wait and the header is about a fifth of a short one, so it is read once and filled in from there.
 */
export const ITEMS_TOOL = {
  ...RECEIPT_TOOL,
  input_schema: { ...RECEIPT_TOOL.input_schema, properties: moneyOnly(RECEIPT_TOOL.input_schema.properties) },
};

function moneyOnly(properties: typeof RECEIPT_TOOL.input_schema.properties) {
  const { merchant_name: _m, venue_kind: _v, printed_time: _t, printed_date: _d, ...money } = properties;
  return money;
}

export const EXTRACT_PROMPT =
  "Transcribe this receipt (which may span several pages/images) as ONE bill using the record_receipt " +
  "tool.\n\n" +
  "YOUR ONLY JOB IS TO READ WHAT IS PRINTED. You are not being asked to add anything up, work anything " +
  "out, or check that the receipt makes sense. Do not sum the items. Do not verify that the parts reach " +
  "the total. Do not adjust, reconcile, or balance any figure, and never change a number you can see to " +
  "make it agree with another number you can see. If two printed figures look inconsistent, record both " +
  "exactly as printed and move on. The arithmetic is done afterwards, in code, from what you record — a " +
  "figure you quietly corrected is a figure that can never be checked.\n\n" +
  "Copy every amount digit for digit, cents included: a line printed $22.74 is \"22.74\", never \"22\", " +
  "\"22.00\", or \"2274\". Dropping the part after the decimal point is the worst thing you can do here; " +
  "these amounts become what real people owe each other.\n\n" +
  "Record every priced line in `items`, and every line of the totals block in `summary` — including ones " +
  "that look redundant. Never record a line at 0 when a price is printed beside it: if a price is hard to " +
  "read, give your best reading of the digits rather than falling back to 0.\n\n" +
  "First decide is_receipt: true only for an itemized purchase receipt or invoice, false for anything " +
  "else (a person, an unrelated app screenshot, a ride-share trip summary, a random photo). If unsure of " +
  "the currency, infer it from the symbols.";

const KINDS: ReadonlySet<string> = new Set([
  "subtotal", "tax", "gratuity", "tip", "discount", "total", "payment", "other",
]);

/** The model's printed-digit transcription -> subunits. Converts; never sums. Summing is `billMath.ts`. */
export function normalizeReceipt(raw: RawReceipt): Receipt {
  return {
    currency: typeof raw?.currency === "string" && raw.currency ? raw.currency : "USD",
    items: (raw?.items ?? []).map((it) => {
      const quantity = Number.isFinite(it?.quantity) && it.quantity > 0 ? Math.floor(it.quantity) : 1;
      return {
        label: String(it?.label ?? ""),
        quantity,
        line_total_subunits: lineTotalSubunits(it, quantity),
      };
    }),
    summary: (raw?.summary ?? []).map((s) => ({
      label: String(s?.label ?? ""),
      // An unrecognised kind becomes "other" rather than being dropped: an amount we can't classify still
      // has to be visible to the reconciler as an unexplained charge.
      kind: (KINDS.has(s?.kind) ? s.kind : "other") as SummaryKind,
      amount_subunits: parseAmountSubunits(s?.amount),
    })),
    is_receipt: raw?.is_receipt !== false,
    merchant_name: normalizeMerchant(raw?.merchant_name),
    venue_kind: VENUE_KINDS.has(raw?.venue_kind ?? "") ? (raw!.venue_kind as VenueKind) : null,
    printed_time: normalizeTime(raw?.printed_time),
    printed_date: normalizeDate(raw?.printed_date),
  };
}

/**
 * Drops a count the model left in front of every name ("3 Fries", quantity 3), which the draft tier does on
 * receipts that print the count first. All lines or none, so a name that starts with a number of its own
 * ("3 in 1 Shawarma") is left alone.
 */
export function withoutLeadingCounts(receipt: Receipt): Receipt {
  const names = receipt.items.map((it) => {
    const m = /^(\d+)(?:\s*x)?\s+(\S.*)$/i.exec(it.label.trim());
    return m && Number(m[1]) === it.quantity ? m[2] : null;
  });
  if (names.length === 0 || names.includes(null)) return receipt;
  return { ...receipt, items: receipt.items.map((it, i) => ({ ...it, label: names[i]! })) };
}

/**
 * A printed line total wins; otherwise a printed unit price times the quantity. The multiplication lives here,
 * not in the model, for the same reason every other sum does: a "2@ 0.99" line is transcribed, never computed.
 */
function lineTotalSubunits(it: RawReceiptItem | undefined, quantity: number): number {
  const printed = parseAmountSubunits(it?.line_total);
  if (printed > 0) return printed;
  return parseAmountSubunits(it?.unit_price) * quantity;
}

const VENUE_KINDS: ReadonlySet<string> = new Set(["restaurant", "cafe", "bar", "grocery", "shop", "other"]);

/** The quick read's header in the itemized read's terms. A kind of spend with no venue ("ride") is `other`. */
export function headerOf(
  quick: { merchant_name: string | null; expense_kind: string | null; printed_time: string | null; printed_date: string | null },
): Header {
  const kind = quick.expense_kind;
  return {
    merchant_name: quick.merchant_name,
    venue_kind: kind === null ? null : VENUE_KINDS.has(kind) ? (kind as VenueKind) : "other",
    printed_time: quick.printed_time,
    printed_date: quick.printed_date,
  };
}

/** Trimmed, length-capped merchant name, or null. It becomes user-visible text, so keep it a short label. */
export function normalizeMerchant(name: unknown): string | null {
  if (typeof name !== "string") return null;
  const trimmed = name.replace(/\s+/g, " ").trim();
  return trimmed ? trimmed.slice(0, 40) : null;
}

/** A real calendar date as "YYYY-MM-DD", or null. Anything else (wrong shape, Feb 30) is dropped. */
export function normalizeDate(date: unknown): string | null {
  if (typeof date !== "string") return null;
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date.trim());
  if (!m) return null;
  const [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])];
  const parsed = new Date(Date.UTC(y, mo - 1, d));
  if (parsed.getUTCFullYear() !== y || parsed.getUTCMonth() !== mo - 1 || parsed.getUTCDate() !== d) return null;
  return `${m[1]}-${m[2]}-${m[3]}`;
}

/** A valid 24-hour "HH:MM", zero-padded, or null. Anything else is dropped rather than half-trusted. */
export function normalizeTime(time: unknown): string | null {
  if (typeof time !== "string") return null;
  const m = /^(\d{1,2}):(\d{2})$/.exec(time.trim());
  if (!m) return null;
  const h = Number(m[1]);
  const min = Number(m[2]);
  if (h > 23 || min > 59) return null;
  return `${String(h).padStart(2, "0")}:${m[2]}`;
}
