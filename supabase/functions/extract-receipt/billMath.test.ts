// Run with:
//   node --experimental-strip-types --test supabase/functions/extract-receipt/billMath.test.ts
import { test } from "node:test";
import assert from "node:assert/strict";
import { normalizeReceipt, type RawReceipt } from "./contract.ts";
import { computeBill, relabelDoubleCountedSubtotals, relabelIncludedTaxes, relabelRepeatedLines } from "./billMath.ts";

// The Tom's Watch Bar receipt from the 2026-08-08 report, printed exactly as it appears:
//
//   1 Bacon Avocado Burger        22.74     Pre-discount Subtotal   107.68
//   3 Strawberry Mint Sparkler    38.22     Discount Total         - 14.24
//   1 Pineapple Ginger Fizz       12.99     Srv Fee (4.00%)           3.74
//   1 Adobo Chicken Tacos         19.49     Subtotal                 97.18
//   1 Loaded Fries                14.24     Tax                       6.32
//     Wise Free App (100%)      - 14.24     Total                   103.50
//                                           Credit                -103.50
//                                           Amount Due                0.00
//
// Note what this receipt does that broke the old schema: it prints TWO subtotals (one before the discount
// and service fee, one after), so a field described as "the subtotal, which must equal the sum of the
// lines" names two different numbers. It also prints a 0.00 "Amount Due" that must never be read as the
// bill's total, and a Credit line equal to the total.
const TOMS: RawReceipt = {
  is_receipt: true,
  currency: "USD",
  items: [
    { label: "Bacon Avocado Burger", quantity: 1, line_total: "22.74" },
    { label: "Strawberry Mint Sparkler", quantity: 3, line_total: "38.22" },
    { label: "Pineapple Ginger Fizz", quantity: 1, line_total: "12.99" },
    { label: "Adobo Chicken Tacos", quantity: 1, line_total: "19.49" },
    { label: "Loaded Fries", quantity: 1, line_total: "14.24" },
  ],
  summary: [
    { label: "Wise Free App (100%)", kind: "discount", amount: "14.24" },
    { label: "Pre-discount Subtotal", kind: "subtotal", amount: "107.68" },
    { label: "Srv Fee (4.00%)", kind: "gratuity", amount: "3.74" },
    { label: "Subtotal", kind: "subtotal", amount: "97.18" },
    { label: "Tax", kind: "tax", amount: "6.32" },
    { label: "Total", kind: "total", amount: "103.50" },
    { label: "Credit", kind: "payment", amount: "103.50" },
    { label: "Amount Due", kind: "payment", amount: "0.00" },
  ],
};

test("the receipt that regressed now reconciles to the cent", () => {
  const math = computeBill(normalizeReceipt(TOMS));
  assert.equal(math.itemSum, 10768);
  assert.equal(math.extras.tax_subunits, 632);
  assert.equal(math.extras.gratuity_subunits, 374);
  assert.equal(math.extras.discount_subunits, 1424);
  assert.equal(math.computedTotal, 10350);
  assert.equal(math.printedTotal, 10350);
  assert.equal(math.residual, 0);
  assert.equal(math.reconciles, true);
});

test("both printed subtotals are kept, and neither is allowed to validate anything", () => {
  const math = computeBill(normalizeReceipt(TOMS));
  assert.deepEqual(math.printedSubtotals, [10768, 9718]);
  // The old gate passed on `Σ lines ≈ subtotal`. Here the lines equal ONE of the two printed subtotals,
  // so that gate would still fire — which is the point: reconciliation must not consult a subtotal at all.
  const bogus = computeBill(normalizeReceipt({
    ...TOMS,
    summary: TOMS.summary.filter((l) => l.kind !== "total"),
  }));
  assert.equal(bogus.printedTotal, 0);
  assert.equal(bogus.reconciles, false, "no printed total means nothing to check against, not a pass");
});

test("the exact cents-truncation draft is now caught instead of passing as verified", () => {
  // What the model actually returned on 2026-08-08, expressed in the new schema.
  const truncated = computeBill(normalizeReceipt({
    ...TOMS,
    items: TOMS.items.map((it) => ({ ...it, line_total: it.line_total.split(".")[0] })),
    summary: [
      { label: "Wise Free App (100%)", kind: "discount", amount: "14" },
      { label: "Srv Fee (4.00%)", kind: "gratuity", amount: "3" },
      { label: "Tax", kind: "tax", amount: "0" },
      { label: "Total", kind: "total", amount: "103.50" },
    ],
  }));
  assert.equal(truncated.computedTotal, 9400);
  assert.equal(truncated.printedTotal, 10350);
  assert.equal(truncated.residual, -950);
  assert.equal(truncated.reconciles, false);
});

test("a 0.00 'Amount Due' can never be mistaken for the bill's total", () => {
  const paidOff = computeBill(normalizeReceipt({
    ...TOMS,
    summary: TOMS.summary.map((l) => (l.label === "Amount Due" ? { ...l, kind: "total" } : l)),
  }));
  // Two `total` lines now: 103.50 and 0.00. The larger wins, so a settled bill is not a free one.
  assert.equal(paidOff.printedTotal, 10350);
  assert.equal(paidOff.reconciles, true);
});

test("a charge with no slot in the app's bill still has to be accounted for", () => {
  const delivery = computeBill(normalizeReceipt({
    is_receipt: true,
    currency: "USD",
    items: [{ label: "Large pepperoni", quantity: 1, line_total: "18.00" }],
    summary: [
      { label: "Delivery fee", kind: "other", amount: "4.99" },
      { label: "Tax", kind: "tax", amount: "1.50" },
      { label: "Total", kind: "total", amount: "24.49" },
    ],
  }));
  assert.equal(delivery.extras.other_subunits, 499);
  assert.equal(delivery.computedTotal, 2449);
  // Without `other` in the sum this reconciles only by ignoring a real $4.99 charge.
  assert.equal(delivery.reconciles, true);
});

test("the comp printed among the items is not double-counted with its Discount Total", () => {
  // Tom's prints the SAME discount twice: "Wise Free App (100%) - 14.24" inline under the dish it comps,
  // and "Discount Total - 14.24" in the totals block. `Pre-discount Subtotal 107.68` equals the five items
  // exactly, which proves the inline line is a preview of the discount and not a sixth item.
  //
  // Recorded once (correct): the bill reconciles.
  assert.equal(computeBill(normalizeReceipt(TOMS)).residual, 0);

  // Recorded twice: $14.24 comes off the bill that was only discounted once.
  const doubled = computeBill(normalizeReceipt({
    ...TOMS,
    summary: [
      { label: "Wise Free App (100%)", kind: "discount", amount: "14.24" },
      ...TOMS.summary,
    ],
  }));
  assert.equal(doubled.extras.discount_subunits, 2848);
  assert.equal(doubled.computedTotal, 8926);
  assert.equal(doubled.residual, -1424);
  assert.equal(doubled.reconciles, false, "a double-counted comp must escalate, not reach the user as verified");
});

test("a negative line among the items is never recorded as an item", () => {
  // The schema's amount pattern has no sign, so a comp cannot be expressed as an item at all — the model
  // has to route it to `summary`. Were it ever to land in items, the item sum would no longer match the
  // printed pre-discount subtotal, which is the signal this pins.
  const items = normalizeReceipt(TOMS).items;
  assert.equal(items.length, 5);
  assert.ok(items.every((i) => i.line_total_subunits > 0));
  assert.equal(items.reduce((s, i) => s + i.line_total_subunits, 0), 10768); // = printed Pre-discount Subtotal
});

test("a blank read does not reconcile via 0 = 0", () => {
  const blank = computeBill(normalizeReceipt({
    is_receipt: true, currency: "USD", items: [], summary: [],
  }));
  assert.equal(blank.computedTotal, 0);
  assert.equal(blank.printedTotal, 0);
  assert.equal(blank.reconciles, false);
});

// New Delhi, 2026-12-11: six items that add up to the printed SUBTOTAL, and section totals the model
// filed under a kind of its own invention, which normalizeReceipt turns into "other".
const NEW_DELHI = {
  is_receipt: true,
  currency: "USD",
  items: [
    { label: "DINNER BUFFET", quantity: 4, line_total: "91.80" },
    { label: "BUTTER CHICKEN", quantity: 1, line_total: "17.50" },
    { label: "CHICKEN BIRYANI", quantity: 1, line_total: "17.95" },
    { label: "GARLIC NAAN", quantity: 1, line_total: "4.50" },
    { label: "MANGO LASSI", quantity: 3, line_total: "15.00" },
    { label: "LEMONADE", quantity: 3, line_total: "9.00" },
  ],
  summary: [
    { label: "FOOD:", kind: "section_total", amount: "131.75" },
    { label: "BEVERAGES:", kind: "section_total", amount: "24.00" },
    { label: "DISCOUNT:", kind: "discount", amount: "0.00" },
    { label: "SUBTOTAL:", kind: "subtotal", amount: "155.75" },
    { label: "TAX:", kind: "tax", amount: "12.46" },
    { label: "TOTAL:", kind: "total", amount: "168.21" },
  ],
};

test("section totals filed as charges are relabeled, and the bill then reconciles", () => {
  const receipt = normalizeReceipt(NEW_DELHI);
  const math = computeBill(receipt);
  assert.equal(math.computedTotal, 32396); // the 323.96 the primary reported
  assert.equal(math.reconciles, false);

  const repaired = relabelDoubleCountedSubtotals(receipt, math);
  assert.ok(repaired);
  const fixed = computeBill(repaired);
  assert.equal(fixed.reconciles, true);
  assert.equal(fixed.computedTotal, 16821);
  assert.equal(fixed.extras.other_subunits, 0);
  assert.equal(fixed.extras.tax_subunits, 1246, "tax is never relabeled");
  assert.deepEqual(repaired.items, receipt.items, "items are never touched");
});

test("a SUBTOTAL line filed as a charge is relabeled on its own", () => {
  const receipt = normalizeReceipt({
    ...NEW_DELHI,
    summary: [
      { label: "SUBTOTAL:", kind: "other", amount: "155.75" },
      { label: "TAX:", kind: "tax", amount: "12.46" },
      { label: "TOTAL:", kind: "total", amount: "168.21" },
    ],
  });
  const repaired = relabelDoubleCountedSubtotals(receipt, computeBill(receipt));
  assert.ok(repaired);
  assert.equal(repaired.summary.find((l) => l.label === "SUBTOTAL:")?.kind, "subtotal");
});

test("a real fee is kept when the gap is not the item sum", () => {
  // A delivery fee plus a misread item: the gap is not the item sum, so nothing here proves a subtotal.
  const receipt = normalizeReceipt({
    ...NEW_DELHI,
    summary: [
      { label: "DELIVERY", kind: "other", amount: "5.00" },
      { label: "TAX:", kind: "tax", amount: "12.46" },
      { label: "TOTAL:", kind: "total", amount: "160.00" },
    ],
  });
  assert.equal(relabelDoubleCountedSubtotals(receipt, computeBill(receipt)), null);
});

test("a gap equal to the item sum with no matching lines is left to escalate", () => {
  // Items doubled some other way (e.g. a line read twice): no summary lines add up to the item sum.
  const receipt = normalizeReceipt({
    ...NEW_DELHI,
    summary: [
      { label: "TAX:", kind: "tax", amount: "12.46" },
      { label: "TOTAL:", kind: "total", amount: "12.46" },
    ],
  });
  assert.equal(relabelDoubleCountedSubtotals(receipt, computeBill(receipt)), null);
});

test("a clean read is returned as-is (null, nothing to repair)", () => {
  const receipt = normalizeReceipt({ ...NEW_DELHI, summary: NEW_DELHI.summary.slice(2) });
  assert.equal(computeBill(receipt).reconciles, true);
  assert.equal(relabelDoubleCountedSubtotals(receipt, computeBill(receipt)), null);
});

// Non Solo Gelato, 2026-12-29: Kenyan prices include VAT, printed below the total for information.
const VAT_INCLUDED = {
  is_receipt: true,
  currency: "KES",
  items: [
    { label: "Passion Juice", quantity: 3, line_total: "1650.000" },
    { label: "Vanilla Scoop", quantity: 2, line_total: "700.000" },
    { label: "Pollo E Funghi Pizza", quantity: 1, line_total: "1890.000" },
    { label: "Crispy Chicken Burger", quantity: 1, line_total: "1850.000" },
    { label: "Mango Juice", quantity: 1, line_total: "550.000" },
  ],
  summary: [
    { label: "Please Pay", kind: "total", amount: "6640.000" },
    { label: "VAT", kind: "tax", amount: "900.339" },
    { label: "Tourism Levy", kind: "tax", amount: "112.542" },
  ],
};

const included = (raw: Parameters<typeof normalizeReceipt>[0]) => {
  const receipt = normalizeReceipt(raw);
  return relabelIncludedTaxes(receipt, computeBill(receipt));
};

test("VAT already inside the prices is not charged again", () => {
  const repaired = included(VAT_INCLUDED);
  assert.ok(repaired);
  const math = computeBill(repaired);
  assert.equal(math.computedTotal, 664000);
  assert.equal(math.extras.tax_subunits, 0);
  assert.equal(math.reconciles, true);
});

test("a restated taxable amount goes with the VAT (Carrefour)", () => {
  const repaired = included({
    ...VAT_INCLUDED,
    items: [{ label: "SHOPPING", quantity: 1, line_total: "5957" }],
    summary: [
      { label: "KES* TOT", kind: "total", amount: "5957" },
      { label: "16% VATABLE AMT", kind: "other", amount: "5135.35" },
      { label: "VAT", kind: "tax", amount: "821.65" },
      { label: "KES MPESA Offline", kind: "payment", amount: "5957" },
    ],
  });
  assert.ok(repaired);
  assert.equal(computeBill(repaired).computedTotal, 595700);
  assert.equal(computeBill(repaired).extras.other_subunits, 0);
});

test("a delivery fee that is really charged survives beside included VAT", () => {
  const repaired = included({
    ...VAT_INCLUDED,
    summary: [
      { label: "Delivery", kind: "other", amount: "200" },
      { label: "Total", kind: "total", amount: "6840" },
      { label: "VAT", kind: "tax", amount: "900.339" },
    ],
  });
  assert.ok(repaired);
  assert.equal(computeBill(repaired).extras.other_subunits, 20000);
});

test("tax is not dropped where the numbers do not prove it was included", () => {
  // US tax is always on top, so a match without it means the subtotal was read as the total.
  assert.equal(included({ ...VAT_INCLUDED, currency: "USD" }), null);
  // The card was charged the taxed amount.
  assert.equal(included({
    ...VAT_INCLUDED,
    summary: [...VAT_INCLUDED.summary, { label: "Card", kind: "payment", amount: "7652.88" }],
  }), null);
  // A misread item: the gap is not the tax.
  assert.equal(included({ ...VAT_INCLUDED, items: VAT_INCLUDED.items.slice(1) }), null);
});

const DISCOUNT_AGAIN = { label: "Discount Total", kind: "discount", amount: "14.24" };

test("a discount recorded under its dish and again in the totals is counted once", () => {
  const receipt = normalizeReceipt({ ...TOMS, summary: [...TOMS.summary, DISCOUNT_AGAIN] });
  const math = computeBill(receipt);
  assert.equal(math.residual, -1424);
  const repaired = relabelRepeatedLines(receipt, math);
  assert.ok(repaired);
  assert.equal(computeBill(repaired).computedTotal, 10350);
  assert.equal(computeBill(repaired).extras.discount_subunits, 1424);
});

test("two genuine equal discounts are both kept", () => {
  const summary = TOMS.summary.map((l) => (l.kind === "total" ? { ...l, amount: "89.26" } : l));
  const receipt = normalizeReceipt({ ...TOMS, summary: [...summary, DISCOUNT_AGAIN] });
  const math = computeBill(receipt);
  assert.equal(math.reconciles, true);
  assert.equal(relabelRepeatedLines(receipt, math), null);
});

test("a repeat that does not explain the gap is left for the stronger model", () => {
  const items = TOMS.items.map((it, i) => (i === 0 ? { ...it, line_total: "12.74" } : it));
  const receipt = normalizeReceipt({ ...TOMS, items, summary: [...TOMS.summary, DISCOUNT_AGAIN] });
  assert.equal(relabelRepeatedLines(receipt, computeBill(receipt)), null);
});
