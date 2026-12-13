import assert from 'node:assert/strict';
import { test, type TestContext } from 'node:test';
import { createServer } from 'vite';
import type { Transport } from '../src/lib/api.ts';

async function fixture(t: TestContext, transport: Transport) {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  t.mock.method(globalThis, 'fetch', () => { throw new Error('No network in fixture'); });
  const storage = new Map<string, string>();
  Object.defineProperty(globalThis, 'sessionStorage', { configurable: true, value: {
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
    removeItem: (key: string) => storage.delete(key),
  } });
  t.after(() => Reflect.deleteProperty(globalThis, 'sessionStorage'));
  const api = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts') as typeof import('../src/lib/store.svelte.ts');
  api.setTransport(async (action, body) => action === 'bill' ? {
    expense: { id: 'bill', currency: 'USD', title: 'Dinner', splitVersion: 1 },
    payer: { userId: 'alice' }, participants: [], items: [{ id: 'line', label: 'Soup' }],
    shares: [], claims: [], pendingEdits: [], namesByUser: {},
  } : transport(action, body));
  return async () => {
    const store = new ClaimStore();
    store.identity = { userId: 'diego', name: 'Diego' };
    store.sessionToken = 'session';
    store.billToken = 'link';
    store.phase = 'claiming';
    await store.refresh();
    return store;
  };
}

test('lost bill payment acknowledgement, reload, retry, then a separate equal payment', async (t) => {
  const ledger = new Map<string, number>();
  const attempts: Record<string, unknown>[] = [];
  const reopen = await fixture(t, async (action, body) => {
    assert.match(action, /^pay(-once)?$/);
    attempts.push(body);
    ledger.set(String(body.requestId ?? crypto.randomUUID()), Number(body.amountSubunits));
    if (attempts.length === 1) throw new Error('Response lost after commit');
    return { ok: true, owedSubunits: 2400, remainingSubunits: 2400 - ledger.size * 500, payments: [] };
  });
  assert.ok(await (await reopen()).pay(500, 'venmo'));
  const reopened = await reopen();
  assert.equal(await reopened.pay(500, 'venmo'), null);
  assert.equal(reopened.myPayments?.remainingSubunits, 1900);
  assert.equal(ledger.size, 1);
  assert.equal(attempts[0].requestId, attempts[1].requestId);
  assert.equal(attempts[0].payerUserId, 'alice');
  assert.equal(attempts[0].currency, 'USD');
  assert.equal(await reopened.pay(500, 'venmo'), null);
  assert.notEqual(attempts[2].requestId, attempts[1].requestId);
  assert.equal(reopened.myPayments?.remainingSubunits, 1400);
});
