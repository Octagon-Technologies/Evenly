// The group page's balances, against the cases `BilateralBalanceTest` pins on the Kotlin side (D-02: one amount per pair).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildDirectedBalances, myDebts, netByPair } from '../src/lib/money/balances.ts';

const s = (payerUserId: string, participantUserId: string, remainingSubunits: number, currency = 'USD') => ({
  payerUserId,
  participantUserId,
  currency,
  remainingSubunits,
});

test('the ledger view keeps both directions (the Bob/Tom case)', () => {
  const debts = buildDirectedBalances([s('tom', 'bob', 5000), s('bob', 'tom', 10000)]);
  assert.deepEqual(debts, [
    { debtorUserId: 'bob', creditorUserId: 'tom', currency: 'USD', amountSubunits: 5000 },
    { debtorUserId: 'tom', creditorUserId: 'bob', currency: 'USD', amountSubunits: 10000 },
  ]);
});

test('the ledger view keeps equal and opposite debts', () => {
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

test('a pair nets to its difference, and says what cancelled', () => {
  const net = { debtorUserId: 'tom', creditorUserId: 'bob', currency: 'USD', amountSubunits: 5000, cancelledSubunits: 5000 };
  assert.deepEqual(netByPair(buildDirectedBalances([s('tom', 'bob', 5000), s('bob', 'tom', 10000)])), [net]);
  assert.deepEqual(netByPair(buildDirectedBalances([s('bob', 'tom', 10000), s('tom', 'bob', 5000)])), [net]);
});

test('money paid ahead is a debt the other way, and nets with what is owed', () => {
  // Alice paid Joe $80 extra in this group and owes Joe nothing else; Joe owes her $30 for a bill as well.
  const net = { debtorUserId: 'joe', creditorUserId: 'alice', currency: 'USD', amountSubunits: 11000, cancelledSubunits: 0 };
  assert.deepEqual(netByPair(buildDirectedBalances([s('alice', 'joe', 3000), s('alice', 'joe', 8000)])), [net]);
});

test('netting never crosses currencies or three people', () => {
  assert.equal(netByPair(buildDirectedBalances([s('joe', 'alice', 100, 'USD'), s('alice', 'joe', 100, 'EUR')])).length, 2);
  assert.equal(netByPair(buildDirectedBalances([s('bob', 'alice', 100), s('joe', 'bob', 100)])).length, 2);
});

test('myDebts splits by side, with an even pair on its own', () => {
  const debts = netByPair(buildDirectedBalances([
    s('joe', 'alice', 100), s('alice', 'bob', 40), s('alice', 'kim', 70), s('kim', 'alice', 70), s('joe', 'bob', 5),
  ]));
  const mine = myDebts(debts, 'alice');
  assert.deepEqual(mine.iOwe.map((d) => d.creditorUserId), ['joe']);
  assert.deepEqual(mine.owedToMe.map((d) => d.debtorUserId), ['bob']);
  assert.equal(mine.even.length, 1);
  assert.equal(mine.even[0].cancelledSubunits, 70);
});
