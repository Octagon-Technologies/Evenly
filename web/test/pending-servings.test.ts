// The instant-tap overlay must produce the same rows the server's `set_web_item_servings` writes.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { withPendingServings } from '../src/lib/lines.ts';
import type { BillResponse } from '../src/lib/api.ts';

const bill = {
  expense: { id: 'e', title: 'Dinner', currency: 'USD', splitVersion: 1, taxSubunits: 0, gratuitySubunits: 0, tipSubunits: 0, tipSplitMode: 'EVEN', discountSubunits: 0 },
  items: [
    { id: 'fries', label: 'Fries', quantity: 2, line_total_subunits: 800, sort_order: 0 },
    { id: 'soda', label: 'Soda', quantity: 1, line_total_subunits: 300, sort_order: 1 },
  ],
  claims: [
    { id: 'c1', item_id: 'fries', user_id: 'a', quantity: 1 },
    { id: 'c2', item_id: 'soda', user_id: 'b', quantity: 1 },
  ],
  shares: [{ id: 's1', item_id: 'fries', user_id: 'b', portion_id: 'fries__slot1', quantity: 1, added_by: 'b' }],
  pendingEdits: [],
  participants: [],
  namesByUser: {},
  payer: { userId: null, name: null, app: null, handle: null },
} as unknown as BillResponse;

test('no pending taps returns the bill untouched', () => {
  assert.equal(withPendingServings(bill, {}), bill);
});

test('a pending line is rebuilt with the server ids; other lines are left alone', () => {
  const out = withPendingServings(bill, { fries: [['a', 'b'], [], ['c']] });
  assert.deepEqual(out.claims.map((c) => c.id), ['c2']);
  assert.deepEqual(
    out.shares.map((s) => [s.id, s.portion_id]),
    [
      ['fries__a__fries__slot0', 'fries__slot0'],
      ['fries__b__fries__slot0', 'fries__slot0'],
      ['fries__c__fries__slot2', 'fries__slot2'],
    ],
  );
});

test('an emptied line has no rows, and a tap on a removed line is ignored', () => {
  const out = withPendingServings(bill, { fries: [], gone: [['a']] });
  assert.equal(out.shares.length, 0);
  assert.deepEqual(out.claims.map((c) => c.id), ['c2']);
});
