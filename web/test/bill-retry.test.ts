import assert from 'node:assert/strict';
import { test, type TestContext } from 'node:test';
import { createServer } from 'vite';
import type { Transport } from '../src/lib/api.ts';

async function fixture(t: TestContext, transport: Transport, fixed = false) {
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
    payer: { userId: 'alice' }, participants: [], items: fixed ? [] : [{ id: 'line', label: 'Soup', quantity: 1, line_total_subunits: 2400 }, { id: 'other', label: 'Salad', quantity: 1, line_total_subunits: 1000 }], fixedShares: fixed ? [{ userId: 'diego', owedSubunits: 2400 }] : [],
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

test('an older failed tap preserves the latest selection on each line through Done', async (t) => {
  const sent: string[][][] = [];
  let reject!: () => void;
  const delay = new Promise<never>((_, fail) => { reject = () => fail(new Error('Offline')); });
  const reopen = await fixture(t, async (action, body) => {
    assert.equal(action, 'servings');
    sent.push(body.servings as string[][]);
    if (sent.length === 1) return delay;
    throw new Error('Offline');
  });
  const store = await reopen();
  store.setServings('line', [['b']]);
  store.setServings('line', [['b', 'c']]);
  reject();
  await store.whenSaved();
  assert.deepEqual(store.failedSave?.servings, [['b', 'c']]);
  store.setServings('other', [['d']]);
  await store.whenSaved();
  await store.setDone(true);
  assert.equal(store.phase, 'claiming');
  assert.ok(store.error?.includes('Soup'));
  store.retrySave();
  await store.whenSaved();
  assert.deepEqual(sent[2], [['b', 'c']]);
  assert.equal(store.failedSave?.itemId, 'other');
});

test('lost add response reuses one claimed dish, including after a reload', async (t) => {
  const added = new Map<string, string>();
  const claims = new Set<string>();
  let first = true;
  const reopen = await fixture(t, async (action, body) => {
    if (action === 'claim') throw new Error('Separate claim failed');
    const id = String(body.requestId ?? crypto.randomUUID());
    added.set(id, String(body.label));
    if (action === 'add-once') claims.add(id);
    if (first) {
      first = false;
      throw new Error('Response lost');
    }
    return { ok: true, editId: 'event', itemId: id };
  });
  const edit = { kind: 'ADD' as const, label: 'Rice', unitPriceSubunits: 1200, quantity: 1 };
  assert.equal(await (await reopen()).editLine(edit), false);
  assert.equal(await (await reopen()).editLine(edit), true);
  assert.deepEqual([...added.values()], ['Rice']);
  assert.deepEqual([...claims], [...added.keys()]);
});

test('only the current matching credit can prove a bill paid, including after a failed refresh', async (t) => {
  let answer: unknown;
  const open = await fixture(t, async () => {
    if (!answer) throw new Error('offline');
    return answer;
  }, true);
  const store = await open();
  answer = { owedSubunits: 2400, remainingSubunits: 0, payments: [{ hereSubunits: 2400 }] };
  await store.loadPayments();
  assert.equal(store.myPayments?.remainingSubunits, 0);
  answer = null;
  await store.loadPayments();
  assert.equal(store.myPayments, null, 'read failure cannot retain a paid badge');
  for (answer of [
    { owedSubunits: 0, remainingSubunits: 0, payments: [] },
    { owedSubunits: 2400, remainingSubunits: 0, payments: [] },
    { owedSubunits: 3000, remainingSubunits: 0, payments: [{ hereSubunits: 3000 }] },
  ]) {
    await store.loadPayments();
    assert.equal(store.verifiedRemaining, null);
  }
  answer = { owedSubunits: 2400, remainingSubunits: 1900, payments: [{ hereSubunits: 500 }] };
  await store.loadPayments();
  assert.equal(store.verifiedRemaining, 1900);
});

test('stale take-off sends the full displayed snapshot and redraws without offering undo', async (t) => {
  const attempts: Record<string, unknown>[] = [];
  const reopen = await fixture(t, async (action, body) => {
    assert.equal(action, 'servings');
    attempts.push(body);
    return { ok: false, reason: 'STALE' };
  });
  const store = await reopen();
  const shown = {
    ...store.lines[0], status: 'OVERCLAIMED' as const, quantity: 1, assigned: 2,
    slots: [['a', 'b'], ['c']], left: -1,
  };
  await store.takeOffServing(shown, 0);
  assert.deepEqual(attempts[0].expected, { quantity: 1, slots: [['a', 'b'], ['c']] });
  assert.deepEqual(attempts[0].servings, [['c']]);
  assert.equal(store.repairUndo, null);
  assert.deepEqual(store.lines[0].slots, [[]]);
  assert.match(store.error ?? '', /servings changed/);
});
