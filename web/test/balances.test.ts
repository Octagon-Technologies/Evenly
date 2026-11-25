// The group page's balances, against the cases `BilateralBalanceTest` pins on the Kotlin side (D-02: never netted).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildDirectedBalances, myDebts } from '../src/lib/money/balances.ts';

const s = (payerUserId: string, participantUserId: string, remainingSubunits: number, currency = 'USD') => ({
  payerUserId,
  participantUserId,
  currency,
  remainingSubunits,
});

test('a pair keeps both directions (the Bob/Tom case)', () => {
  const debts = buildDirectedBalances([s('tom', 'bob', 5000), s('bob', 'tom', 10000)]);
  assert.deepEqual(debts, [
    { debtorUserId: 'bob', creditorUserId: 'tom', currency: 'USD', amountSubunits: 5000 },
    { debtorUserId: 'tom', creditorUserId: 'bob', currency: 'USD', amountSubunits: 10000 },
  ]);
});

test('equal and opposite debts never cancel', () => {
  assert.equal(buildDirectedBalances([s('joe', 'alice', 500), s('alice', 'joe', 500)]).length, 2);
});

test('the same direction sums across expenses', () => {
  assert.deepEqual(buildDirectedBalances([s('joe', 'alice', 1000), s('joe', 'alice', 250)]), [
    { debtorUserId: 'alice', creditorUserId: 'joe', currency: 'USD', amountSubunits: 1250 },
  ]);
});

test('a triangle is never simplified', () => {
  const debts = buildDirectedBalances([s('bob', 'alice', 100), s('joe', 'bob', 100)]);
  assert.equal(debts.length, 2);
});

test('currencies never net against each other', () => {
  const debts = buildDirectedBalances([s('joe', 'alice', 100, 'USD'), s('alice', 'joe', 100, 'EUR')]);
  assert.equal(debts.length, 2);
});

test('settled and credit shares are ignored', () => {
  assert.deepEqual(buildDirectedBalances([s('joe', 'alice', 0), s('joe', 'bob', -50)]), []);
});

test('myDebts splits by side', () => {
  const debts = buildDirectedBalances([s('joe', 'alice', 100), s('alice', 'bob', 40)]);
  const mine = myDebts(debts, 'alice');
  assert.equal(mine.iOwe[0].creditorUserId, 'joe');
  assert.equal(mine.owedToMe[0].debtorUserId, 'bob');
});
