import { test } from 'node:test';
import assert from 'node:assert/strict';
import { payLink } from '../src/lib/payLink.ts';

test('venmo uses the app scheme with amount and encoded note', () => {
  assert.equal(
    payLink('venmo', '@andrew-chelimo', 6845, 'USD', 'Evenly: Dinner · Naan'),
    'venmo://paycharge?txn=pay&recipients=@andrew-chelimo&amount=68.45&note=Evenly%3A%20Dinner%20%C2%B7%20Naan',
  );
});

test('cash app and paypal match the app templates', () => {
  assert.equal(payLink('CASHAPP', '$andrew', 105, 'USD', ''), 'https://cash.app/$andrew/1.05');
  assert.equal(payLink('paypal', 'andrewc', 2000, 'usd', ''), 'https://paypal.me/andrewc/20.00USD');
});

test('a handle cannot add its own amount', () => {
  assert.equal(payLink('cashapp', 'bob/99.99', 100, 'USD', ''), 'https://cash.app/bob%2F99.99/1.00');
  assert.equal(
    payLink('venmo', 'bob&amount=99', 100, 'USD', ''),
    'venmo://paycharge?txn=pay&recipients=bob%26amount%3D99&amount=1.00&note=',
  );
});

test('no link for zelle, other currencies, no handle or nothing owed', () => {
  assert.equal(payLink('zelle', 'a@b.com', 100, 'USD', ''), null);
  assert.equal(payLink('venmo', '@a', 100, 'KES', ''), null);
  assert.equal(payLink('venmo', null, 100, 'USD', ''), null);
  assert.equal(payLink('venmo', '@a', 0, 'USD', ''), null);
});
