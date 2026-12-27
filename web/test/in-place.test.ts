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
  return { vite, prefetch, calls, open, settle, stores };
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

test('Change and Keep preserve the session; a successful new pick releases and rebinds', async (t) => {
  const { calls, open, settle } = await fixture(t);
  const store = open(1);
  calls.find(c => c.action === 'bill')!.answer(bill(1));
  calls.find(c => c.action === 'resolve')!.answer({state: 'welcome_back', header, identity: {userId: 'diego', name: 'Diego'}});
  await settle();
  const change = store.changeName();
  await settle();
  calls.filter(c => c.action === 'resolve').at(-1)!.answer({state: 'pick_name', header, candidates: [{userId: 'diego', name: 'Diego', evidence: []}, {userId: 'abel', name: 'Abel', evidence: []}]});
  await change;
  assert.equal(store.sessionToken, 's');
  assert.deepEqual(store.candidates.map(c => c.userId), ['diego', 'abel']);
  await store.claimPlaceholder('diego', 'pick_name_list');
  assert.equal(calls.some(c => c.action === 'claim-placeholder'), false);
  assert.equal(store.phase, 'claiming');
  assert.equal(store.sessionToken, 's');
  assert.equal(calls.filter(c => c.action === 'release').length, 0);
  const again = store.changeName();
  await settle();
  calls.filter(c => c.action === 'resolve').at(-1)!.answer({state: 'pick_name', header, candidates: [{userId: 'diego', name: 'Diego', evidence: []}, {userId: 'abel', name: 'Abel', evidence: []}]});
  await again;
  const pick = store.claimPlaceholder('abel', 'pick_name_list');
  await settle();
  calls.find(c => c.action === 'claim-placeholder')!.answer({won: true, sessionToken: 'next', userId: 'abel', name: 'Abel', header});
  await settle();
  calls.find(c => c.action === 'release')!.answer({ok: true, released: true});
  await pick;
  assert.equal(store.sessionToken, 'next');
  assert.equal(store.identity?.name, 'Abel');
});

test('results labels and amounts follow payer, owes, partial and paid states', async () => {
  const { resultHero } = await import('../src/lib/results.ts');
  assert.deepEqual(resultHero(true, 'Bob', 305080, null), {label: 'Your share', amount: 305080, paid: false});
  assert.deepEqual(resultHero(false, 'Bob', 359600, 359600), {label: 'You owe Bob', amount: 359600, paid: false});
  assert.deepEqual(resultHero(false, 'Bob', 359600, 100000), {label: 'You still owe Bob', amount: 100000, paid: false});
  assert.deepEqual(resultHero(false, 'Bob', 359600, 0), {label: 'You paid Bob', amount: 359600, paid: true});
});


test('group Change and Keep retain the binding; picking another member rebinds the group aliases', async (t) => {
  const { vite, calls, settle } = await fixture(t);
  const { JoinStore } = await vite.ssrLoadModule('/src/lib/join.svelte.ts') as typeof import('../src/lib/join.svelte.ts');
  const sessions = await vite.ssrLoadModule('/src/lib/session.ts') as typeof import('../src/lib/session.ts');
  const storage = new Map<string, string>();
  Object.assign(window, { localStorage: {
    get length() { return storage.size; },
    key: (i: number) => [...storage.keys()][i] ?? null,
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
    removeItem: (key: string) => storage.delete(key),
  } });
  const inviteHeader = { groupName: 'Trip', emoji: '🍜', memberCount: 2, memberNames: ['Joy', 'Abel'] };
  const join = new JoinStore('invite');
  join.header = inviteHeader;
  join.phase = 'pick_name';
  const initial = join.claim('joy');
  await settle();
  calls.find(c => c.action === 'invite-claim')!.answer({won: true, sessionToken: 'joy-session', userId: 'joy', name: 'Joy'});
  await initial;
  sessions.saveSessionToken('bill', 'Trip', 'joy-session');
  const view: import('../src/lib/api.ts').GroupView = {
    header: { groupName: 'Trip', emoji: '🍜', baseCurrency: 'KES' },
    me: { userId: 'joy', name: 'Joy' },
    readOnly: false,
    billTokens: { expense: 'bill' },
    members: [], expenses: [], payments: [], edits: [],
  };
  const candidates = [{userId: 'joy', name: 'Joy', evidence: []}, {userId: 'abel', name: 'Abel', evidence: []}];
  const change = async () => {
    const pending = join.changeName('joy-session', view);
    await settle();
    calls.filter(c => c.action === 'invite-resolve').at(-1)!.answer({state: 'pick_name', header: inviteHeader, candidates});
    await pending;
  };
  await change();
  assert.deepEqual(join.candidates.map(c => c.userId), ['joy', 'abel']);
  await join.claim('joy');
  assert.equal(calls.filter(c => c.action === 'invite-claim').length, 1);
  await change();
  join.keepName();
  assert.equal(join.phase, 'joined');
  assert.equal(join.sessionToken, 'joy-session');
  assert.equal(sessions.tokenForInvite('invite'), 'joy-session');
  assert.equal(calls.filter(c => c.action === 'release').length, 0);
  await change();
  const picked = join.claim('abel');
  await settle();
  calls.filter(c => c.action === 'invite-claim').at(-1)!.answer({won: true, sessionToken: 'abel-session', userId: 'abel', name: 'Abel'});
  await settle();
  calls.find(c => c.action === 'release')!.answer({ok: true, released: true});
  await picked;
  assert.equal(join.sessionToken, 'abel-session');
  assert.equal(join.me, 'Abel');
  assert.equal(sessions.tokenForBill('bill'), 'abel-session');
  assert.equal(sessions.tokenForInvite('invite'), 'abel-session');
  assert.equal(sessions.tokenForGroup('Trip'), 'abel-session');
});

test('home opens the summary without finishing, and waits for picks before leaving the list', async t => {
  const { calls, vite, settle } = await fixture(t);
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts');
  const store = new ClaimStore();
  store.sessionToken = 's';
  const start = store.start('link');
  calls.find(c => c.action === 'resolve')!.answer({state: 'welcome_back', header, identity: {userId: 'diego', name: 'Diego'}});
  await start;
  assert.equal(store.phase, 'welcome_back');
  calls.find(c => c.action === 'bill')!.answer(bill(1));
  await settle();
  await store.openSummary();
  assert.equal(store.phase, 'summary');
  assert.equal(store.directSummary, true);
  assert.equal(store.claimEntry, 'welcome_back');
  assert.equal(calls.some(c => c.action === 'done'), false);
  store.backToClaiming();
  assert.equal(store.directSummary, false);
  store.setServings('line', [['diego']]);
  const home = store.goHome();
  await settle();
  assert.equal(store.phase, 'claiming');
  calls.find(c => c.action === 'servings')!.answer({ ok: true, bill: bill(2) });
  await home;
  assert.equal(store.phase, 'welcome_back');
  assert.equal(store.sessionToken, 's');
  assert.equal(calls.some(c => c.action === 'release'), false);
});

test("I'm done on a group bill hands over to the group page with the guest's share, never the bill summary", async t => {
  const { calls, vite, settle, stores } = await fixture(t);
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts');
  const store = new ClaimStore();
  stores.push(store);
  const done: unknown[] = [];
  store.openFromGroup({ billToken: 'link', sessionToken: 's', identity: { userId: 'diego', name: 'Diego' }, header, version: 1,
    details: null, onrelease() {}, async ondone(picks: unknown) { done.push(picks); } });
  const mine = { ...bill(1), claims: [{ id: 'c', item_id: 'line', user_id: 'diego', quantity: 1 }] };
  calls.find(c => c.action === 'bill')!.answer(mine);
  await settle();
  const finished = store.setDone(true);
  await settle();
  assert.deepEqual(done, [], 'waits for the server to take it');
  calls.find(c => c.action === 'done')!.answer({ ok: true });
  await finished;
  assert.deepEqual(done, [{ title: 'Dinner', shareSubunits: 900, currency: 'USD', payerUserId: 'alice' }]);
  assert.notEqual(store.phase, 'summary');
});

test("I'm done that did not send stays on the items", async t => {
  const { calls, vite, settle, stores } = await fixture(t);
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts');
  const store = new ClaimStore();
  stores.push(store);
  let left = false;
  store.openFromGroup({ billToken: 'link', sessionToken: 's', identity: { userId: 'diego', name: 'Diego' }, header, version: 1,
    details: null, onrelease() {}, async ondone() { left = true; } });
  calls.find(c => c.action === 'bill')!.answer(bill(1));
  await settle();
  const finished = store.setDone(true);
  await settle();
  calls.find(c => c.action === 'done')!.fail();
  await finished;
  assert.equal(left, false);
  assert.equal(store.phase, 'claiming');
  assert.ok(store.error);
});

test("I'm done on a one-time split still ends on its summary", async t => {
  const { calls, vite, settle, stores } = await fixture(t);
  const { ClaimStore } = await vite.ssrLoadModule('/src/lib/store.svelte.ts');
  const store = new ClaimStore();
  stores.push(store);
  store.sessionToken = 's';
  const start = store.start('link');
  calls.find(c => c.action === 'resolve')!.answer({ state: 'welcome_back', header: { ...header, kind: 'quick' }, identity: { userId: 'diego', name: 'Diego' } });
  await start;
  calls.find(c => c.action === 'bill')!.answer(bill(1));
  await settle();
  await store.enterClaiming();
  const finished = store.setDone(true);
  await settle();
  calls.find(c => c.action === 'done')!.answer({ ok: true });
  await settle();
  calls.filter(c => c.action === 'bill').at(-1)!.answer(bill(2));
  await finished;
  assert.equal(store.phase, 'summary');
});

test('finished picks are read once', async t => {
  const { vite } = await fixture(t);
  const nav = await vite.ssrLoadModule('/src/lib/navigate.ts') as typeof import('../src/lib/navigate.ts');
  const picks = { title: 'Dinner', shareSubunits: 900, currency: 'USD', payerUserId: 'alice' };
  nav.onNavigate(() => {});
  Object.assign(globalThis, { location: { pathname: '/b/link' }, history: { state: null, replaceState() {} } });
  t.after(() => { Reflect.deleteProperty(globalThis, 'location'); Reflect.deleteProperty(globalThis, 'history'); });
  nav.openInPlace('/j/group', picks);
  assert.deepEqual(nav.takeFinishedPicks(), picks);
  assert.equal(nav.takeFinishedPicks(), null);
});
