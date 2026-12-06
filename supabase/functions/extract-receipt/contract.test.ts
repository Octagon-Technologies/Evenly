// node --experimental-strip-types --test supabase/functions/extract-receipt/contract.test.ts
//
// The header fields (merchant, venue kind, printed time) only feed the app's suggested bill name, so a
// bad value must be dropped to null rather than reach a user-visible title.
import { test } from "node:test";
import assert from "node:assert/strict";
import { normalizeReceipt, type RawReceipt } from "./contract.ts";

const base: RawReceipt = { currency: "USD", items: [], summary: [], is_receipt: true };

test("header fields pass through when well-formed", () => {
  const r = normalizeReceipt({ ...base, merchant_name: "  Tavolo   Trattoria ", venue_kind: "restaurant", printed_time: "8:05" });
  assert.equal(r.merchant_name, "Tavolo Trattoria");
  assert.equal(r.venue_kind, "restaurant");
  assert.equal(r.printed_time, "08:05");
});

test("missing or malformed header fields become null", () => {
  const r = normalizeReceipt({ ...base, merchant_name: "   ", venue_kind: "casino", printed_time: "8:05 PM" });
  assert.equal(r.merchant_name, null);
  assert.equal(r.venue_kind, null);
  assert.equal(r.printed_time, null);
  const none = normalizeReceipt(base);
  assert.equal(none.merchant_name, null);
  assert.equal(none.printed_time, null);
});

test("out-of-range times are dropped and long names capped", () => {
  assert.equal(normalizeReceipt({ ...base, printed_time: "24:10" }).printed_time, null);
  assert.equal(normalizeReceipt({ ...base, merchant_name: "x".repeat(80) }).merchant_name?.length, 40);
});

test("printed date passes through only as a real YYYY-MM-DD", () => {
  assert.equal(normalizeReceipt({ ...base, printed_date: "2026-11-20" }).printed_date, "2026-11-20");
  assert.equal(normalizeReceipt({ ...base, printed_date: " 2026-02-28 " }).printed_date, "2026-02-28");
  assert.equal(normalizeReceipt({ ...base, printed_date: "2026-02-30" }).printed_date, null);
  assert.equal(normalizeReceipt({ ...base, printed_date: "20/11/2026" }).printed_date, null);
  assert.equal(normalizeReceipt(base).printed_date, null);
});

// Round1 Philadelphia, 2026-12-05: "2@ 0.99" lines were read as line totals on all four passes, so the
// draft summed to 2.97 against a 9.90 subtotal and never reconciled.
test("a per-unit price is multiplied by the quantity in code", () => {
  const r = normalizeReceipt({
    ...base,
    items: [
      { label: "Mint Chocolate Chip", quantity: 2, unit_price: "0.99" },
      { label: "Vanilla", quantity: 4, unit_price: "0.99" },
      { label: "Cookies & Cream", quantity: 4, unit_price: "0.99" },
    ],
  });
  assert.deepEqual(r.items.map((i) => i.line_total_subunits), [198, 396, 396]);
  assert.equal(r.items.reduce((s, i) => s + i.line_total_subunits, 0), 990);
});

test("a printed line total wins over a unit price", () => {
  const r = normalizeReceipt({ ...base, items: [{ label: "Wings", quantity: 3, line_total: "38.22", unit_price: "12.74" }] });
  assert.equal(r.items[0].line_total_subunits, 3822);
});
