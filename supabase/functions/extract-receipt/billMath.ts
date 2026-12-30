// All arithmetic for a scanned receipt. Every sum, difference, and comparison the extraction pipeline
// performs happens here, in integer minor units, from figures the model only ever transcribed.
//
// The model does not do this work and is never asked to. Two production defects on 2026-08-08 came from
// asking it to (see contract.ts): it rescaled dollars to cents by truncation, and it was given a field
// whose value was defined as the sum of its own other fields, which made the validation gate a check of
// the model against itself. A gate that reads only the model's output validates nothing.
//
// The flow this module exists for:
//
//   1. The model transcribes items and the totals block.               (contract.ts)
//   2. `computeBill` adds it up and compares against the PRINTED grand total.   (here)
//   3. If they disagree by exactly the item sum, a printed subtotal was filed as a charge; it is relabeled
//      here (`relabelDoubleCountedSubtotals`). If they disagree by exactly the tax, the prices already
//      include it (`relabelIncludedTaxes`). Any other gap escalates to the stronger model. (index.ts)
//
// Step 2 is unconditional and deterministic. Exposing it as a tool the model may choose to call would put
// "does the math happen at all" in the model's hands; running it in code every time does not.

import type { Receipt, SummaryKind, SummaryLine } from "./contract.ts";

/** Reconciliation slack. A real POS total can sit a cent off its own lines through per-line tax rounding. */
export const RECONCILE_TOLERANCE_SUBUNITS = 2;

/** The extras the app's bill model can hold, summed from the transcribed totals block. */
export interface BillExtras {
  tax_subunits: number;
  gratuity_subunits: number;
  tip_subunits: number;
  discount_subunits: number;
  /** Printed charges we have no field for (a delivery fee, a bottle deposit, a card surcharge). */
  other_subunits: number;
}

export interface BillMath {
  extras: BillExtras;
  /** Σ every item line. */
  itemSum: number;
  /** itemSum + tax + gratuity + tip + other − discount. What the receipt should come to. */
  computedTotal: number;
  /** The grand total as PRINTED, transcribed by the model. 0 when the receipt printed none we could read. */
  printedTotal: number;
  /** computedTotal − printedTotal. 0 is a clean read; anything else is a misread we have not explained. */
  residual: number;
  /** Every printed subtotal, kept for diagnostics — never used to validate. */
  printedSubtotals: number[];
  reconciles: boolean;
}

function sumKind(summary: SummaryLine[], kind: SummaryKind): number {
  return summary.reduce((s, l) => (l.kind === kind ? s + l.amount_subunits : s), 0);
}

/**
 * The grand total, from the totals block. A receipt often prints several `total`-ish lines (an order
 * total, then a card charge, then "Amount Due $0.00"); `payment` lines are classified apart precisely so
 * a $0.00 amount-due line can never be mistaken for the bill being free. Among `total` lines we take the
 * LARGEST: a partial-payment or change-due line transcribed as a total would otherwise silently shrink
 * the bill, and a bill is never smaller than the amount charged for it.
 */
function printedTotalOf(summary: SummaryLine[]): number {
  return summary.reduce((max, l) => (l.kind === "total" && l.amount_subunits > max ? l.amount_subunits : max), 0);
}

/** Adds up a transcribed receipt and checks it against the printed grand total. Pure integer arithmetic. */
export function computeBill(receipt: Receipt): BillMath {
  const summary = receipt.summary ?? [];
  const extras: BillExtras = {
    tax_subunits: sumKind(summary, "tax"),
    gratuity_subunits: sumKind(summary, "gratuity"),
    tip_subunits: sumKind(summary, "tip"),
    discount_subunits: sumKind(summary, "discount"),
    other_subunits: sumKind(summary, "other"),
  };

  const itemSum = (receipt.items ?? []).reduce((s, it) => s + (it.line_total_subunits ?? 0), 0);
  const computedTotal = itemSum
    + extras.tax_subunits
    + extras.gratuity_subunits
    + extras.tip_subunits
    + extras.other_subunits
    - extras.discount_subunits;

  const printedTotal = printedTotalOf(summary);
  const residual = computedTotal - printedTotal;

  return {
    extras,
    itemSum,
    computedTotal,
    printedTotal,
    residual,
    printedSubtotals: summary.filter((l) => l.kind === "subtotal").map((l) => l.amount_subunits),
    // A printed total of 0 is not a reconciliation, it is a receipt whose total we failed to read. Without
    // this the 0 = 0 case would report every blank scan as perfectly reconciled.
    reconciles: printedTotal > 0 && Math.abs(residual) <= RECONCILE_TOLERANCE_SUBUNITS,
  };
}

/** Whether two readings charge the same: every line's count and price in order, every extra, and the total. */
export function sameMoney(a: { receipt: Receipt; math: BillMath }, b: { receipt: Receipt; math: BillMath }): boolean {
  const money = ({ receipt, math }: { receipt: Receipt; math: BillMath }) =>
    JSON.stringify([receipt.items.map((it) => [it.quantity, it.line_total_subunits]), math.extras, math.printedTotal]);
  return money(a) === money(b);
}

/** "2274" -> "22.74", for the arithmetic we show the model and for log lines. Integer arithmetic only. */
export function fmt(subunits: number): string {
  const sign = subunits < 0 ? "-" : "";
  const abs = Math.abs(subunits);
  return `${sign}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, "0")}`;
}

/** Summary kinds that add to the bill and that a printed subtotal can be mis-filed as. */
const ADDITIVE_KINDS = new Set<SummaryKind>(["other", "gratuity", "tip"]);

/** Subset search is 2^n; a real totals block has a handful of additive lines, so past this we don't guess. */
const MAX_RELABEL_CANDIDATES = 12;

/**
 * Repairs the one misread that is provable from the receipt's own printed numbers: a subtotal line (a
 * "SUBTOTAL", or section totals like "FOOD" + "BEVERAGES") filed as an additive charge, which counts the
 * items twice. Returns the receipt with the smallest set of such lines relabeled `subtotal`, or null.
 *
 * It fires only when two independent agreements hold: the gap to the printed grand total equals our sum of
 * the item lines, and some additive summary lines add up to that same item sum. The items, the lines, and
 * the printed total are three separately transcribed figures, so this is not a gate of the model against
 * itself. It never changes an amount and never touches an item, tax, or discount. Before this existed the
 * pipeline paid a re-read and an escalation (about 10s) to reach the same answer (New Delhi, 2026-12-11).
 */
export function relabelDoubleCountedSubtotals(receipt: Receipt, math: BillMath): Receipt | null {
  if (math.reconciles || math.printedTotal <= 0 || math.itemSum <= 0) return null;
  if (Math.abs(math.residual - math.itemSum) > RECONCILE_TOLERANCE_SUBUNITS) return null;

  const summary = receipt.summary ?? [];
  const candidates = indicesOf(summary, (l) => ADDITIVE_KINDS.has(l.kind));
  if (candidates.length === 0 || candidates.length > MAX_RELABEL_CANDIDATES) return null;

  const best = smallestSubset(summary, candidates, math.itemSum);
  return best ? relabeled(receipt, best, "subtotal") : null;
}

/** Kinds a receipt prints beside an item or in the totals and then restates in a summary block. */
const RESTATED_KINDS = new Set<SummaryKind>(["discount", "gratuity", "tax"]);

/**
 * Drops one charge or discount that was recorded twice (a comp under its dish and again as "Discount
 * Total"). Returns the receipt with the repeat marked `included`, or null.
 *
 * It fires only when two lines share a kind and an amount and removing one lands on the printed total, so
 * two genuine equal discounts are left alone.
 */
export function relabelRepeatedLines(receipt: Receipt, math: BillMath): Receipt | null {
  if (math.reconciles || math.printedTotal <= 0 || math.itemSum <= 0) return null;
  const summary = receipt.summary ?? [];
  for (const i of indicesOf(summary, (l) => RESTATED_KINDS.has(l.kind))) {
    const repeated = summary.slice(0, i).some((l) => l.kind === summary[i].kind && l.amount_subunits === summary[i].amount_subunits);
    const repaired = repeated ? relabeled(receipt, [i], "included") : null;
    if (repaired) return repaired;
  }
  return null;
}

/** Tax is added on top of the listed prices here, so a total that matches without it is a misread total. */
const TAX_ADDED_CURRENCIES = new Set(["USD", "CAD"]);

/** Charges besides tax that a tax summary can restate: a taxable amount, a levy, an included service charge. */
const INCLUDABLE_KINDS = new Set<SummaryKind>(["other", "gratuity"]);

/**
 * Handles prices that already include tax (Kenya, the EU, the UK). Those receipts print the VAT as
 * information, so adding it counts it twice. Returns the receipt with every tax line, plus any restated
 * amount needed to explain the gap, marked `included`; null when the printed numbers do not prove it.
 *
 * It fires only when the gap to the printed total is exactly those lines, i.e. the items reach the printed
 * total without them. Items, tax lines and total are separately transcribed, so this is not the model
 * checked against itself. Before this existed every such receipt paid for an escalation that read the same
 * figures, then reached the user with the VAT added on top (Non Solo Gelato, 2026-12-29).
 */
export function relabelIncludedTaxes(receipt: Receipt, math: BillMath): Receipt | null {
  if (math.reconciles || math.printedTotal <= 0 || math.itemSum <= 0) return null;
  if (TAX_ADDED_CURRENCIES.has(receipt.currency.toUpperCase())) return null;

  const summary = receipt.summary ?? [];
  const taxes = indicesOf(summary, (l) => l.kind === "tax");
  if (taxes.length === 0) return null;
  // A payment for the taxed amount means the "total" we read was really the pre-tax subtotal.
  if (summary.some((l) => l.kind === "payment" && Math.abs(l.amount_subunits - math.computedTotal) <= RECONCILE_TOLERANCE_SUBUNITS)) {
    return null;
  }

  const unexplained = math.residual - math.extras.tax_subunits;
  if (Math.abs(unexplained) <= RECONCILE_TOLERANCE_SUBUNITS) return relabeled(receipt, taxes, "included");
  const candidates = indicesOf(summary, (l) => INCLUDABLE_KINDS.has(l.kind));
  if (unexplained < 0 || candidates.length > MAX_RELABEL_CANDIDATES) return null;
  const restated = smallestSubset(summary, candidates, unexplained);
  return restated ? relabeled(receipt, [...taxes, ...restated], "included") : null;
}

function indicesOf(summary: SummaryLine[], matches: (line: SummaryLine) => boolean): number[] {
  return summary.map((l, i) => (matches(l) && l.amount_subunits > 0 ? i : -1)).filter((i) => i >= 0);
}

/** The fewest of [candidates] whose amounts add up to [target], or null. */
function smallestSubset(summary: SummaryLine[], candidates: number[], target: number): number[] | null {
  let best: number[] | null = null;
  for (let mask = 1; mask < 1 << candidates.length; mask++) {
    const picked = candidates.filter((_, bit) => mask & (1 << bit));
    if (best && picked.length >= best.length) continue;
    const sum = picked.reduce((s, i) => s + summary[i].amount_subunits, 0);
    if (Math.abs(sum - target) <= RECONCILE_TOLERANCE_SUBUNITS) best = picked;
  }
  return best;
}

/** [receipt] with the lines at [indices] given [kind], or null when that still does not reconcile. */
function relabeled(receipt: Receipt, indices: number[], kind: SummaryKind): Receipt | null {
  const picked = new Set(indices);
  const repaired: Receipt = { ...receipt, summary: receipt.summary.map((l, i) => (picked.has(i) ? { ...l, kind } : l)) };
  return computeBill(repaired).reconciles ? repaired : null;
}
