import assert from 'node:assert/strict';
import { test } from 'node:test';
import { allocate } from '../src/lib/money/allocate.ts';
import { amount, money, parseAmount } from '../src/lib/format.ts';

test('an app bill and a typed payment use the same hundredths in every currency', () => {
  for (const code of ['JPY', 'USD', 'KES', 'KRW', 'KWD']) {
    assert.equal(parseAmount('1001', code), 100100, code);
    assert.equal(parseAmount(amount(100100, code), code), 100100);
    assert.equal(parseAmount('12,34', code), 1234);
  }
  assert.equal(parseAmount('1.005', 'USD'), null);
  assert.equal(parseAmount('9999999999999999', 'JPY'), null);
});

test('a whole yen hides trailing zeros, but an uneven split and partial payment round-trip', () => {
  const { a, b, c } = allocate(100100, [['a', 1], ['b', 1], ['c', 1]]);
  assert.deepEqual([a, b, c], [33367, 33367, 33366]);
  const left = a - parseAmount('100', 'JPY')!;
  assert.equal(left, 23367);
  assert.equal(amount(left, 'JPY'), '233.67');
  assert.equal(parseAmount(amount(left, 'JPY'), 'JPY'), left);
  for (const [raw, expected] of [[100100, 1001], [23367, 233.67]] as const) {
    const digits = raw % 100 === 0 ? 0 : 2;
    assert.equal(money(raw, 'JPY'), new Intl.NumberFormat(undefined, {
      style: 'currency', currency: 'JPY', currencyDisplay: 'narrowSymbol',
      minimumFractionDigits: digits, maximumFractionDigits: digits,
    }).format(expected));
  }
  assert.equal(amount(1, 'USD'), '0.01');
  assert.equal(amount(100, 'USD'), '1.00');
});

import { compatibleScale } from '../../supabase/functions/web-claim/moneyScale.ts';

test('cached bundles cannot record an ambiguous JPY payment', () => {
  assert.equal(compatibleScale({}, 'jpy'), false);
  assert.equal(compatibleScale({}, 'USD'), true);
  assert.equal(compatibleScale({ ledgerScale: 0 }, 'JPY'), false);
  assert.equal(compatibleScale({ ledgerScale: 2 }, 'JPY'), true);
});
