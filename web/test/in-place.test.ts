import assert from 'node:assert/strict';
import { test, type TestContext } from 'node:test';
import { createServer } from 'vite';

const bill = (version: number, label = 'Soup') => ({
  version, expense: { id: 'bill', currency: 'USD', title: 'Dinner', splitVersion: 1 }, payer: { userId: 'alice' },
  participants: [{ userId: 'diego', name: 'Diego', doneAt: null }], items: [{ id: 'line', label, quantity: 1, line_total_subunits: 900 }],
  fixedShares: [], shares: [], claims: [], pendingEdits: [], namesByUser: {},
});
const header = { kind: 'group' as const, groupName: 'Trip', title: 'Dinner', currency: 'USD', totalSubunits: 900, itemCount: 1, claimedCount: 0, participantCount: 1 };

/** Every call waits until the test answers it, so what shows before the server does can be checked. */
async function fixture(t: TestContext) {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  const api = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const prefetch = await vite.ssrLoadModule('/src/lib/prefetch.ts') as typeof import('../src/lib/prefetch.ts');
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts') as typeof import('../src/lib/store.svelte.ts');
  // After the modules load: they take a `window` at import to mean a real browser with history.
  const events = { addEventListener() {}, removeEventListener() {} };
  Object.assign(globalThis, { window: events, document: { ...events, visibilityState: 'hidden' } });
  const stores: Array<{ stopPolling(): void }> = [];
  t.after(() => { stores.forEach((s) => s.stopPolling()); Reflect.deleteProperty(globalThis, 'window'); Reflect.deleteProperty(globalThis, 'document'); });
  const calls: Array<{ action: string; answer: (v: unknown) => void; fail: () => void }> = [];
  api.setTransport((action) => new Promise((answer, reject) =>
    calls.push({ action, answer, fail: () => reject(new api.ApiError('NETWORK', 0)) })));
  const open = (version: number) => {
    const store = new ClaimStore();
    store.openFromGroup({ billToken: 'link', sessionToken: 's', identity: { userId: 'diego', name: 'Diego' }, header, version, details: null, onrelease() {} });
    stores.push(store);
    return store;
  };
  const settle = () => new Promise((r) => setTimeout(r, 5));
  return { prefetch, calls, open, settle };
}

test('a prefetched bill is on screen before the server answers anything', async (t) => {
  const { prefetch, calls, open, settle } = await fixture(t);
  prefetch.prefetchBill('link', 5);
  calls[0].answer(bill(5));
  await settle();
  const store = open(5);
  assert.equal(store.phase, 'claiming');
  assert.deepEqual(store.lines.map((l) => l.label), ['Soup']);
});

test('rows older than the group are not offered, and a tap joins the read already on its way', async (t) => {
  const { prefetch, calls, open, settle } = await fixture(t);
  prefetch.putBill('link', bill(4) as never);
  prefetch.prefetchBill('link', 5);
  const store = open(5);
  assert.equal(store.phase, 'claiming');
  assert.equal(store.bill, null);
  assert.equal(calls.filter((c) => c.action === 'bill').length, 1);
  calls[0].answer(bill(5, 'Ramen'));
  await settle();
  assert.deepEqual(store.lines.map((l) => l.label), ['Ramen']);
});

test('a slow read cannot put older rows back in the cache', async (t) => {
  const { prefetch } = await fixture(t);
  prefetch.putBill('link', bill(9, 'New') as never);
  prefetch.putBill('link', bill(8, 'Old') as never);
  assert.equal(prefetch.peekBill('link', 9)?.items[0].label, 'New');
});

test('leaving with a refused pick says which one', async (t) => {
  const { prefetch, calls, open, settle } = await fixture(t);
  prefetch.putBill('link', bill(5) as never);
  const store = open(5);
  store.setServings('line', [['diego']]);
  const left = store.leave();
  calls.find((c) => c.action === 'servings')!.fail();
  await settle();
  assert.match((await left) ?? '', /"Soup" didn't save/);
});
