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

test('add missing Chips writes zero claims and reuses the request after a lost acknowledgement', async (t) => {
  const requests: Record<string, unknown>[] = [];
  const journal = new Map<string, string>();
  const bill = {
    expense: { id: 'bill', currency: 'KES', title: 'Dinner', splitVersion: 2 },
    payer: { userId: 'alice' }, participants: [{ userId: 'diego', name: 'Diego', doneAt: null }],
    items: [{ id: 'chips', label: 'Chips', quantity: 2, line_total_subunits: 70000 }],
    claims: [], shares: [], pendingEdits: [], namesByUser: {},
  };
  const reopen = await fixture(t, async (action, body) => {
    assert.equal(action, 'add-line-once');
    requests.push(body);
    journal.set(String(body.requestId), 'chips');
    if (requests.length === 1) throw new Error('Response lost after adding');
    return { ok: true, itemId: 'chips', bill };
  });
  const line = { label: 'Chips', quantity: 2, unitSubunits: 35000 };
  assert.equal((await (await reopen()).addMissingLine(line)).ok, false);
  const store = await reopen();
  assert.deepEqual(await store.addMissingLine(line), { ok: true, itemId: 'chips' });
  assert.equal(requests[0].requestId, requests[1].requestId);
  assert.equal(journal.size, 1);
  assert.equal(store.bill?.claims.length, 0);
  assert.equal(store.bill?.shares.length, 0);
  assert.equal(store.lines[0].assigned, 0);
  assert.equal(store.lines[0].lineTotalSubunits, 70000);
  assert.equal(store.changesOpen, true);
});

test('one bill edit request carries all changes and retries with the same id', async (t) => {
  const requests: Record<string, unknown>[] = [];
  const reopen = await fixture(t, async (action, body) => {
    assert.equal(action, 'bill-edit-once');
    requests.push(body);
    if (requests.length === 1) throw new Error('Lost acknowledgement');
    return { ok: true, bill: {
      expense: { id: 'bill', currency: 'USD', title: 'Lunch', splitVersion: 2 }, payer: { userId: 'alice' },
      participants: [], items: [], claims: [], shares: [], pendingEdits: [], namesByUser: {},
    } };
  });
  const edit = {
    baseSplitVersion: 1,
    details: { title: { base: 'Dinner', value: 'Lunch' }, date: { base: '2026-12-21', value: '2026-12-22' } },
    charges: { tip: { base: 0, value: 500 } },
    lines: [{ op: 'edit' as const, itemId: 'line', label: 'Tomato soup', base: { label: 'Soup' } }],
  };
  const store = await reopen();
  assert.equal((await store.saveBillEdit(edit)).ok, false);
  assert.equal((await store.saveBillEdit(edit)).ok, true);
  assert.equal(requests[0].requestId, requests[1].requestId);
  assert.deepEqual(requests[0], requests[1]);
  assert.equal(store.changesOpen, true);
});

import { appendOrReuseLine, buildBillEdit, draftLine, focusAddedLine, priceChanged, quantityChange, rebaseBillEdit, type DraftLine } from '../src/lib/billEditing.ts';
import { mergeBillChanges } from '../src/lib/billChanges.ts';
import type { BillChange, BillEditCurrent, BillResponse, GroupEdit } from '../src/lib/api.ts';

const original: BillEditCurrent = {
  splitVersion: 3,
  details: { title: 'Breakfast', date: '2026-12-21', categoryId: 'food', payerId: 'abel' },
  charges: { tax: 0, gratuity: 0, other: 0, tip: 100, discount: 0 },
  lines: [{ itemId: 'croissant', label: 'Croissant', quantity: 1, lineTotalSubunits: 90000 }],
};

test('only overlapping stale fields ask for a choice; title, payer, and item price survive', () => {
  const rows = original.lines.map(l => draftLine(l, 'KES'));
  priceChanged(rows[0], 'total', '950.01', 'KES');
  const edit = buildBillEdit(original, { ...original.details, title: 'Brunch', payerId: 'joy' }, { ...original.charges, tip: 200 }, rows, 'KES');
  const current = { ...original, splitVersion: 4, charges: { ...original.charges, tip: 300 }, lines: [{ ...original.lines[0], label: 'Butter croissant' }] };
  const pending = rebaseBillEdit(edit, current);
  assert.deepEqual(pending.conflicts.map(c => c.key), ['charges.tip']);
  assert.equal(pending.edit.details?.title?.value, 'Brunch');
  assert.equal(pending.edit.details?.payerId?.value, 'joy');
  assert.equal(pending.edit.lines[0].lineTotalSubunits, 95001);
  assert.equal(pending.edit.lines[0].label, undefined);
  assert.equal(pending.edit.baseSplitVersion, 4);
  assert.deepEqual(rebaseBillEdit(edit, current, { 'charges.tip': 'mine' }).edit.charges?.tip, { base: 300, value: 200 });
  assert.equal(rebaseBillEdit(edit, current, { 'charges.tip': 'theirs' }).edit.charges?.tip, undefined);
});

test('quantity one minus requests removal, and an odd total stays exact', () => {
  const row = draftLine(original.lines[0], 'KES');
  assert.equal(quantityChange(row, -1, 'KES'), 'remove');
  assert.equal(row.quantity, 1);
  quantityChange(row, 1, 'KES');
  priceChanged(row, 'total', '900.01', 'KES');
  assert.equal(buildBillEdit(original, original.details, original.charges, [row], 'KES').lines[0].lineTotalSubunits, 90001);
  row.removed = true;
  assert.equal(buildBillEdit(original, original.details, original.charges, [row], 'KES').lines[0].op, 'remove');
});

test('Add item reuses empty row, focuses name and scrolls the add button into view', (t) => {
  const rows: DraftLine[] = [];
  assert.equal(appendOrReuseLine(rows, () => 'new'), 'new');
  assert.equal(appendOrReuseLine(rows, () => 'duplicate'), 'new');
  assert.equal(rows.length, 1);
  rows[0].label = 'Chips';
  assert.equal(appendOrReuseLine(rows, () => 'next'), 'next');
  const calls: string[] = [];
  Object.defineProperty(globalThis, 'window', { configurable: true, value: { visualViewport: undefined } });
  t.after(() => Reflect.deleteProperty(globalThis, 'window'));
  Object.defineProperty(globalThis, 'requestAnimationFrame', { configurable: true, value: (run: () => void) => { run(); return 0; } });
  t.after(() => Reflect.deleteProperty(globalThis, 'requestAnimationFrame'));
  focusAddedLine({ focus: () => calls.push('focus') } as unknown as HTMLInputElement, {} as HTMLElement,
    { scrollIntoView: () => calls.push('scroll') } as unknown as HTMLElement);
  assert.deepEqual(calls, ['focus', 'scroll', 'scroll']);
});

test('changes combine three sources, newest first, with safe Undo and an undone state', () => {
  function item(id: string, at: number, kind: BillChange['kind'], undone = false): BillChange {
    return { id, item_id: 'croissant', kind, proposed_label: 'Croissant', proposed_quantity: 1,
      proposed_unit_price_subunits: 90000, previous_label: 'Bread', previous_quantity: 1,
      previous_unit_price_subunits: 80000, proposed_by: 'abel', proposed_at: at,
      decided_at: at, decided_by: 'joy', decision: undone ? 'UNDONE' : 'APPLIED' };
  }
  const state = { title: 'Breakfast', amount: 90000, payer: 'abel', split_mode: 'ITEMIZED', shares: [], tip: 100, tax: 0 };
  const field: GroupEdit = { id: 'field', expenseId: 'bill', actorUserId: 'joy', createdAt: 4, undone: false, before: state, after: { ...state, title: 'Brunch', tip: 300 } };
  const bill: BillResponse = {
    expense: { id: 'bill', title: 'Breakfast', currency: 'KES', splitVersion: 1 },
    items: [], claims: [], shares: [], participants: [], payer: { userId: 'abel', name: 'Abel', app: null, handle: null },
    pendingEdits: [item('old', 1, 'ADD'), item('new', 3, 'RELABEL'), item('undone', 0, 'REMOVE', true)],
    webExpenseEdits: [field],
    expenseHistory: [{ id: 'app', actorUserId: 'abel', createdAt: 5, kind: 'EDITED' }],
    namesByUser: { abel: 'Abel', joy: 'Joy' },
  };
  const changes = mergeBillChanges(bill, [], {}, 'KES');
  assert.equal(changes[0].sentence, 'edited this bill in the app');
  assert.equal(changes[0].canUndo, false);
  assert.equal(changes.filter(r => r.editId === 'field').length, 2);
  assert.equal(changes.find(r => r.editId === 'new')?.canUndo, true);
  assert.equal(changes.find(r => r.editId === 'old')?.note, 'Changed again since');
  assert.equal(changes.find(r => r.editId === 'old')?.canUndo, false);
  assert.equal(changes.find(r => r.editId === 'undone')?.note, 'Undone by Joy');
});

test('Undo refusal hides the changed-since entry even before the next poll', async (t) => {
  const reopen = await fixture(t, async (action, body) => {
    assert.equal(action, 'undo');
    assert.equal(body.editId, 'old');
    return { ok: false, reason: 'CHANGED_SINCE', changed: false };
  });
  const store = await reopen();
  assert.equal(store.changesOpen, false);
  await store.undoChange('old');
  assert.deepEqual(store.refusedUndoIds, ['old']);
});

test('the browser mock follows the bill edit, add, stale and undo contracts', async (t) => {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  t.mock.method(globalThis, 'fetch', () => { throw new Error('No network in fixture'); });
  Object.defineProperty(globalThis, 'location', { configurable: true, value: { search: '?mock&stale&latency=0' } });
  t.after(() => Reflect.deleteProperty(globalThis, 'location'));
  const { api, groupApi } = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const { installMockTransport } = await vite.ssrLoadModule('/src/lib/mock.ts') as typeof import('../src/lib/mock.ts');
  installMockTransport();
  const token = 'mockmockmockmock', session = 'mock-session';
  await api.claimPlaceholder(token, 'u-purity');
  const initial = await api.bill(token);
  assert.equal(initial.pendingEdits.length, 1);
  assert.equal(initial.pendingEdits[0].canUndo, true);
  assert.equal(initial.webExpenseEdits?.length, 1);
  assert.equal(initial.expenseHistory?.[0].kind, 'EDITED');
  assert.ok(initial.expense.date);
  assert.equal(initial.expense.categoryId, 'food');
  const initialTitle = initial.expense.title;
  const initialTip = initial.expense.tipSubunits!;
  const requestId = crypto.randomUUID();
  const edit = {
    baseSplitVersion: initial.expense.splitVersion,
    details: { title: { base: initialTitle, value: 'Dinner' } },
    charges: { tip: { base: initialTip, value: initialTip + 500 } },
    lines: [{ op: 'edit' as const, itemId: 'i-juice', lineTotalSubunits: 551, base: { lineTotalSubunits: 450 } }],
  };
  const stale = await api.editBillOnce(token, session, requestId, edit);
  assert.ok(!stale.ok && stale.reason === 'STALE');
  assert.deepEqual(stale.conflicts, ['charges.tip']);
  assert.equal(stale.current.actorName, 'Mary');
  assert.equal(stale.bill.expense.title, initialTitle);
  assert.equal(stale.current.charges.tip, initialTip + 100);

  const rebased = rebaseBillEdit(edit, stale.current, { 'charges.tip': 'mine' }).edit;
  const saveId = crypto.randomUUID();
  const saved = await api.editBillOnce(token, session, saveId, rebased);
  assert.ok(saved.ok && saved.changed);
  assert.equal(saved.splitVersion, stale.current.splitVersion + 1);
  assert.equal(saved.bill.expense.title, 'Dinner');
  assert.equal(saved.bill.expense.tipSubunits, initialTip + 500);
  assert.equal(saved.bill.items.find(i => i.id === 'i-juice')?.line_total_subunits, 551);
  assert.equal(saved.expenseEditIds.length, 2);
  assert.equal(saved.editIds.length, 1);
  assert.deepEqual(await api.editBillOnce(token, session, saveId, rebased), saved);
  const reuse = await api.editBillOnce(token, session, saveId, { ...rebased, details: {} });
  assert.ok(!reuse.ok && reuse.reason === 'REQUEST_REUSED');
  const oldEdit = saved.bill.pendingEdits.find(e => e.id === initial.pendingEdits[0].id)!;
  assert.equal(oldEdit.changedSince, true);
  assert.equal(oldEdit.canUndo, false);
  const blocked = await api.undo(token, session, oldEdit.id);
  assert.equal(blocked.reason, 'CHANGED_SINCE');
  assert.equal(blocked.changed, false);

  const addId = crypto.randomUUID(), chips = { label: 'Chips', quantity: 2, lineTotalSubunits: 701 };
  const added = await api.addLineOnce(token, session, addId, chips);
  assert.ok(added.ok);
  assert.equal(added.bill.items.find(i => i.id === added.itemId)?.line_total_subunits, 701);
  assert.equal(added.bill.claims.some(c => c.item_id === added.itemId), false);
  assert.equal(added.bill.shares.some(s => s.item_id === added.itemId), false);
  assert.deepEqual(await api.addLineOnce(token, session, addId, chips), added);
  const undone = await api.undo(token, session, added.editId);
  assert.ok(undone.ok && undone.changed);
  assert.ok(!undone.bill?.items.some(i => i.id === added.itemId));
  assert.equal((await api.undo(token, session, added.editId)).changed, false);
  // A replay after undo returns the original ADD result without creating a second dish.
  const replay = await api.addLineOnce(token, session, addId, chips);
  assert.ok(replay.ok && replay.itemId === added.itemId);
  assert.ok(!replay.bill.items.some(i => i.id === added.itemId));

  const titleEdit = saved.bill.webExpenseEdits!.find(e => e.id === saved.expenseEditIds[0])!;
  const groupToken = 'mockgroupmockgroup';
  const groupSave = await api.editBillOnce(groupToken, session, crypto.randomUUID(), {
    baseSplitVersion: saved.splitVersion,
    details: { title: { base: 'Dinner', value: 'Ramen' } },
  }, initial.expense.id);
  assert.ok(groupSave.ok);
  const blockedTitle = await api.undo(groupToken, session, titleEdit.id, undefined, initial.expense.id);
  assert.equal(blockedTitle.reason, 'CHANGED_SINCE');
  const groupBill = await api.bill(groupToken, { expenseId: initial.expense.id, sessionToken: session });
  assert.equal(groupBill.expense.title, 'Ramen');
  const group = await groupApi.view(groupToken, session);
  assert.equal(group.expenses.find(e => e.id === groupBill.expense.id)?.title, 'Ramen');
});

test('lowering a quantity and making it N servings again leaves the line total alone', async (t) => {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  t.mock.method(globalThis, 'fetch', () => { throw new Error('No network in fixture'); });
  Object.defineProperty(globalThis, 'location', { configurable: true, value: { search: '?mock&latency=0' } });
  t.after(() => Reflect.deleteProperty(globalThis, 'location'));
  const { api } = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const { installMockTransport } = await vite.ssrLoadModule('/src/lib/mock.ts') as typeof import('../src/lib/mock.ts');
  installMockTransport();
  const token = 'mockmockmockmock', session = 'mock-session', itemId = 'i-chicken-2';
  await api.claimPlaceholder(token, 'u-purity');
  const { expense } = await api.bill(token);
  const lowered = await api.editBillOnce(token, session, crypto.randomUUID(), {
    baseSplitVersion: expense.splitVersion,
    lines: [{ op: 'edit', itemId, quantity: 1, lineTotalSubunits: 3600, base: { quantity: 2, lineTotalSubunits: 3600 } }],
  });
  assert.ok(lowered.ok);
  const restored = await api.edit(token, session, {
    kind: 'REQUANTITY', itemId, quantity: 2, expected: { quantity: 1, slots: [['u-bob'], ['u-steve']] },
  });
  assert.ok(restored.ok);
  const line = (await api.bill(token)).items.find(i => i.id === itemId);
  assert.deepEqual([line?.quantity, line?.line_total_subunits], [2, 3600]);
});

test('adding a group member and a typed name keeps the guest and leaves assignments for Done', async t => {
  const vite = await createServer({ server: { middlewareMode: true, ws: false, watch: null } });
  t.after(() => vite.close());
  t.mock.method(globalThis, 'fetch', () => { throw new Error('No network in fixture'); });
  Object.defineProperty(globalThis, 'location', { configurable: true, value: { search: '?mock&latency=0' } });
  t.after(() => Reflect.deleteProperty(globalThis, 'location'));
  const { api } = await vite.ssrLoadModule('/src/lib/api.ts') as typeof import('../src/lib/api.ts');
  const { installMockTransport } = await vite.ssrLoadModule('/src/lib/mock.ts') as typeof import('../src/lib/mock.ts');
  installMockTransport();
  const token = 'mockmockmockmock', session = 'mock-session';
  await api.claimPlaceholder(token, 'u-purity');
  const before = await api.bill(token);
  const member = before.groupMembers?.find(m => !before.participants.some(p => p.userId === m.userId));
  assert.ok(member);
  const added = await api.addBillPerson(token, session, { userId: member.userId });
  assert.ok(added.ok);
  assert.ok(added.bill.participants.some(p => p.userId === member.userId));
  const named = await api.addBillPerson(token, session, { name: 'Sam R' });
  assert.ok(named.ok);
  assert.deepEqual(named.bill.claims, before.claims);
  assert.deepEqual(named.bill.shares, before.shares);
  const duplicate = await api.addBillPerson(token, session, { name: 'sam   r' });
  assert.ok(!duplicate.ok && duplicate.reason === 'NAME_TAKEN');
  assert.equal(duplicate.userId, named.userId);
  const saved = await api.servings(token, session, 'i-chicken-2', [['u-bob'], ['u-steve', member.userId, named.userId]],
    { quantity: 2, slots: [['u-bob'], ['u-steve']] });
  assert.ok(saved.ok);
  assert.equal((await api.bill(token)).shares.find(s => s.user_id === named.userId)?.portion_id, 'i-chicken-2__slot1');
});
