import assert from 'node:assert/strict';
import { test } from 'node:test';
import { alsoPaidFor, payerChangeBody, payerChangeTitle, removeLabel } from '../src/lib/payerChange.ts';
import type { BlockingPayment } from '../src/lib/api.ts';

// Same sentences as the app's PaymentsInTheWayTest.kt.
const names: Record<string, string> = { a: 'Andrew', k: 'Kevin', m: 'Mia', s: 'Sam' };
const nameOf = (id: string) => names[id];
const paid = (fromUserId: string, toUserId = 'a'): BlockingPayment =>
  ({ ids: [fromUserId], fromUserId, toUserId, amountSubunits: 1400, currency: 'USD', app: 'VENMO', settledAt: 1, alsoFor: [] });

test('payer change wording matches the app', () => {
  assert.equal(payerChangeTitle('s', null, nameOf), 'Change who paid to Sam?');
  assert.equal(payerChangeBody([paid('k')], 's', null, nameOf), 'Kevin already paid Andrew for this. Remove that payment, and Kevin will owe Sam instead.');
  assert.equal(payerChangeBody([paid('k'), paid('m')], 's', null, nameOf), "2 people already paid Andrew for this. Remove their payments, and they'll owe Sam instead.");
  assert.equal(payerChangeBody([paid('k'), paid('k')], 's', null, nameOf), 'Kevin already paid Andrew for this. Remove those payments, and Kevin will owe Sam instead.');
  assert.equal(payerChangeBody([paid('k')], 's', 'k', nameOf), "You already paid Andrew for this. Remove that payment, and you'll owe Sam instead.");
  assert.equal(payerChangeTitle('k', 'k', nameOf), 'Change who paid to you?');
  assert.equal(payerChangeBody([paid('m')], 'k', 'k', nameOf), 'Mia already paid Andrew for this. Remove that payment, and Mia will owe you instead.');
  assert.equal(payerChangeBody([paid('s')], 's', null, nameOf), 'Sam already paid Andrew for this. Remove that payment to change who paid.');
  assert.equal(removeLabel(1), 'Remove payment and save');
  assert.equal(removeLabel(2), 'Remove 2 payments and save');
  assert.equal(alsoPaidFor([]), null);
  assert.equal(alsoPaidFor(['Uber', 'Groceries']), 'Also paid for Uber and Groceries. Those will be unpaid again.');
});
