import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createServer } from 'vite';

import type { Transport } from '../src/lib/api.ts';

test('group payment writes stay separate from screenshots and reject overlapping submits', async (t) => {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  t.mock.method(globalThis, 'fetch', () => { throw new Error('Unexpected real network call'); });
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {} });
  t.after(() => Reflect.deleteProperty(globalThis, 'window'));
  const api = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const { GroupStore } = await vite.ssrLoadModule('/src/lib/group.svelte.ts') as typeof import('../src/lib/group.svelte.ts');
  const store = new GroupStore('fixture-token', 'fixture-session');
  const calls: Array<{ action: string; body: Record<string, unknown> }> = [];
  const view = { me: { userId: 'me' }, expenses: [], members: [] };
  let record: Promise<{ ok: boolean; settlementId: string }> | null = null;
  let loseNextResponse = false;
  let denyAccess = false;
  const transport: Transport = async (action, body) => {
    calls.push({ action, body });
    if (action === 'group-view') return view;
    if (action === 'group-pay') {
      if (denyAccess) throw new api.ApiError('SESSION_REQUIRED', 401);
      if (loseNextResponse) {
        loseNextResponse = false;
        throw new api.ApiError('NETWORK', 0);
      }
      return record;
    }
    if (action === 'group-payment-proof') throw new api.ApiError('BACKEND', 500);
    throw new Error('Unexpected action ' + action);
  };
  api.setTransport(transport);
  await store.load();
  const debt = { creditorUserId: 'them', debtorUserId: 'me', currency: 'USD', amountSubunits: 10000 };
  const requestId = store.paymentRequestId(debt, 2000, null);
  let finish!: (res: { ok: boolean; settlementId: string }) => void;
  record = new Promise((resolve) => { finish = resolve; });
  const saving = store.pay(debt, 2000, null, requestId);
  assert.equal((await store.pay(debt, 2000, null, requestId)).settlementId, null);
  assert.equal(calls.filter((call) => call.action === 'group-pay').length, 1);
  const sent = calls.find((call) => call.action === 'group-pay')!.body;
  assert.equal(sent.net, true);
  assert.equal(sent.expenseId, null);
  finish({ ok: true, settlementId: 'paid' });
  assert.deepEqual(await saving, { problem: null, settlementId: 'paid' });

  const screenshot = { data: 'fixture', mimeType: 'image/png' };
  assert.ok(await store.setProof('paid', screenshot));
  assert.ok(await store.setProof('paid', screenshot));
  assert.equal(calls.filter((call) => call.action === 'group-pay').length, 1);
  assert.deepEqual(
    calls.filter((call) => call.action === 'group-payment-proof').map((call) => call.body.settlementId),
    ['paid', 'paid'],
  );

  const lostRequestId = store.paymentRequestId(debt, 2000, null);
  assert.notEqual(lostRequestId, requestId);
  loseNextResponse = true;
  assert.ok((await store.pay(debt, 2000, null, lostRequestId)).problem);
  assert.equal(store.paymentRequestId(debt, 2000, null), lostRequestId);
  assert.equal((await store.pay(debt, 2000, null, lostRequestId)).settlementId, 'paid');
  assert.deepEqual(
    calls.filter((call) => call.action === 'group-pay').map((call) => call.body.requestId),
    [requestId, lostRequestId, lostRequestId],
  );

  await store.pay(debt, 500, 'bill-1', store.paymentRequestId(debt, 500, 'bill-1'));
  assert.equal(calls.filter((call) => call.action === 'group-pay').at(-1)!.body.net, undefined);

  denyAccess = true;
  assert.ok((await store.pay(debt, 2000, null, crypto.randomUUID())).problem);
  assert.equal(store.phase, 'gone');
  assert.equal(store.view, null);
  await store.load();
  assert.equal(store.phase, 'gone');
});
