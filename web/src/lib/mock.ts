/**
 * A canned bill, in memory, for walking the flow without a live link: `npm run dev` then
 * `http://localhost:5177/?b=mockmockmockmock&mock`.
 *
 * **Dev only.** `main.ts` imports this behind `import.meta.env.DEV`, so it is dead code in a build.
 * It is a UI fixture, not a second implementation: it stores rows and hands them back, and every
 * number the screens show still comes from the real money engine.
 *
 * Query flags, so the states that are hard to reach on purpose can still be walked:
 *   `?mock`               → an unknown visitor, group has placeholders → frame 1
 *   `?mock&as=new`        → no placeholders at all                     → frame 2
 *   `?mock&home=none|some|done|paid|payer` → returning guest, itemized bill
 *   `?mock&as=purity`     → a recognised returning guest               → frame 3
 *   `?mock&state=expired` → legacy expiry or temporary refusal          → frame 9
 *   `?mock&state=gone`    → revoked / deleted
 *   `?mock&stale`         → Mary's tip edit races the next Edit bill save, once
 *   `?mock&race=payer`    → every "I paid" loses the causal race (spec E25)
 *   `?mock&owed`          → on `/j/`: Andrew, who paid the ramen bill, already owes Purity more than her share of it
 *
 * The group invite page takes the same fixture: `/j/01a16973-8c78-7001-9dd8-3bdbc21b7339?mock`
 * (add `&as=new` for an empty list, `&as=purity` for a returning guest, then Back for "Your groups";
 * `&home=many` puts a bill, a one-time split and a revoked link on it too). Typing "Mary" hits the
 * exact-duplicate block; "Purityy" gets the "did you mean her?" suggestion. After picking a name the page
 * becomes the group page (docs/features/web-group-page.md), served by the `group-*` cases below.
 */

import { ApiError, setTransport, type ApiErrorCode } from './api.ts';
import { splitBill, toSplitInput } from './money/index.ts';
import type { AppBillEdit, BillChange, BillChargeFields, BillDetailsFields, BillEditRefusal, BillEditRequest, BillLineEdit, BillResponse, EditKind, ExpenseState, GroupEdit } from './api.ts';
import { billSnapshot, CHARGE_FIELDS, DETAIL_FIELDS } from './billEditing.ts';
import { buildLines, servingSnapshot, type ServingSnapshot } from './lines.ts';
import { allocate } from './money/allocate.ts';
import { rememberLink, saveInviteSession, saveSessionToken } from './session.ts';

interface MockItem {
  id: string;
  label: string;
  quantity: number;
  line_total_subunits: number;
  sort_order: number;
}

const NAMES: Record<string, string> = {
  'u-andrew': 'Andrew',
  'u-mary': 'Mary',
  'u-bob': 'Bob',
  'u-steve': 'Steve',
  'u-mo': 'Mo',
  'u-purity': 'Purity',
  'u-jane': 'Jane',
  'u-kim': 'Kim',
};

/** Mutable, because a guest's edit APPLIES (spec §2.7) — the fixture has to move with it or the mock
 *  walkthrough would still be showing the model this feature replaced. */
const ITEMS: MockItem[] = [
  { id: 'i-chicken-1', label: 'Chicken', quantity: 1, line_total_subunits: 1800, sort_order: 1 },
  { id: 'i-chicken-2', label: 'Chicken', quantity: 2, line_total_subunits: 3600, sort_order: 2 },
  { id: 'i-juice', label: 'Juice', quantity: 1, line_total_subunits: 450, sort_order: 3 },
  { id: 'i-soda', label: 'Soda', quantity: 1, line_total_subunits: 400, sort_order: 4 },
  { id: 'i-edamame', label: 'Edamame', quantity: 3, line_total_subunits: 1350, sort_order: 5 },
  { id: 'i-katsu', label: 'Katsu curry', quantity: 2, line_total_subunits: 3200, sort_order: 6 },
  { id: 'i-ramen', label: 'Tonkotsu ramen', quantity: 3, line_total_subunits: 4200, sort_order: 7 },
  { id: 'i-gyoza', label: 'Gyoza', quantity: 2, line_total_subunits: 1400, sort_order: 8 },
];

interface Claim {
  id: string;
  item_id: string;
  user_id: string;
  quantity: number;
}
interface Share {
  id: string;
  item_id: string;
  user_id: string;
  portion_id: string | null;
  quantity: number;
  added_by: string | null;
}

const state = {
  claims: [
    { id: 'c1', item_id: 'i-chicken-1', user_id: 'u-mary', quantity: 1 },
    { id: 'c2', item_id: 'i-chicken-2', user_id: 'u-bob', quantity: 1 },
    { id: 'c3', item_id: 'i-chicken-2', user_id: 'u-steve', quantity: 1 },
    { id: 'c4', item_id: 'i-edamame', user_id: 'u-andrew', quantity: 1 },
    { id: 'c5', item_id: 'i-edamame', user_id: 'u-mo', quantity: 1 },
  ] as Claim[],
  shares: [] as Share[],
  items: ITEMS.map(i => ({ ...i })),
  /** The bill's change log. Named for the wire field, which is named for the table. */
  pendingEdits: [] as BillChange[],
  webExpenseEdits: [] as GroupEdit[],
  expenseHistory: [] as AppBillEdit[],
  title: 'Tuk Tuk Kitchen',
  date: '2026-11-23',
  categoryId: 'food' as string | null,
  charges: { tax: 1340, gratuity: 0, other: 0, tip: 2800, discount: 0 } satisfies BillChargeFields,
  /** The causal Zone-2 version a payer write is decided against (spec §5.5, E25). */
  splitVersion: 1,
  participants: ['u-andrew', 'u-mary', 'u-bob', 'u-steve', 'u-mo', 'u-purity', 'u-kim'],
  doneAt: null as number | null,
  payerUserId: 'u-andrew',
  me: null as string | null,
  /** The guest's payments back to the payer (one-time-splits B4). The ceiling comes from the same bill as the summary. */
  myPayments: [] as Array<{ id: string; amountSubunits: number; hereSubunits: number; app: string | null; settledAt: number }>,
  myOwedSubunits: 0,
  seq: 0,
};

function paymentsView() {
  const paid = state.myPayments.reduce((n, p) => n + p.hereSubunits, 0);
  return {
    owedSubunits: state.myOwedSubunits,
    remainingSubunits: Math.max(state.myOwedSubunits - paid, 0),
    payments: [...state.myPayments].sort((a, b) => b.settledAt - a.settledAt),
  };
}

// The flags the page was opened with: moving between pages in place changes the address.
const SEARCH = typeof location === 'undefined' ? '' : location.search;

function flag(name: string): string | null {
  return new URLSearchParams(SEARCH).get(name);
}

function nextId(prefix: string): string {
  state.seq += 1;
  return `${prefix}-${state.seq}`;
}

/** `?mock&quick`: a one-time even split (the Airport Uber), nothing to claim, the guest still owes. */
const QUICK = typeof location !== 'undefined' && new URLSearchParams(location.search).has('quick');

function header() {
  if (QUICK) {
    return {
      kind: 'quick', payerName: 'andrew chelimo', groupName: 'One-time', title: 'Airport Uber', currency: 'USD',
      totalSubunits: 4960, itemCount: 0, claimedCount: 0, participantCount: 4,
    };
  }
  return {
    // `?grouplink`: a group bill's link, which opens its group once the guest has a name.
    ...(flag('grouplink') !== null ? { kind: 'group', groupToken: 'mockgroupmockgroup' } : {}),
    groupName: 'Ramen night',
    title: state.title,
    currency: 'USD',
    totalSubunits: billTotal(),
    itemCount: state.items.length,
    claimedCount: new Set(state.claims.map((c) => c.item_id)).size,
    participantCount: state.participants.length,
  };
}

/** Throws the same `ApiError` the real transport does, so the error paths are exercised, not bypassed. */
function fail(code: ApiErrorCode, status: number): never {
  throw new ApiError(code, status);
}

function ensureParticipant(userId: string) {
  if (!state.participants.includes(userId)) state.participants.push(userId);
}

/** The one rule this fixture has to model faithfully: joining converts a solo claim into a portion. */
function joinPortion(itemId: string, userId: string, portionId: string | null): string {
  state.claims = state.claims.filter((c) => !(c.item_id === itemId && c.user_id === userId));
  state.shares = state.shares.filter((s) => !(s.item_id === itemId && s.user_id === userId));

  let pid = portionId;
  if (!pid) {
    const existing = state.shares.find((s) => s.item_id === itemId && s.portion_id);
    if (existing) pid = existing.portion_id;
  }
  if (!pid) {
    const solo = state.claims.find((c) => c.item_id === itemId);
    pid = nextId('p');
    if (solo) {
      state.claims = state.claims.filter((c) => c !== solo);
      for (let i = 0; i < solo.quantity; i++) {
        state.shares.push({
          id: nextId('s'),
          item_id: itemId,
          user_id: solo.user_id,
          portion_id: pid,
          quantity: 1,
          added_by: solo.user_id,
        });
      }
    }
  }
  const quantity = state.shares.find((s) => s.portion_id === pid)?.quantity ?? 1;
  state.shares.push({
    id: nextId('s'),
    item_id: itemId,
    user_id: userId,
    portion_id: pid,
    quantity,
    added_by: state.me,
  });
  return pid;
}


// ── The web group page fixture: a few bills with real share rows, so balances come from the real math. ──

interface MockShare { id: string; userId: string; owedSubunits: number; exactSubunits: number | null; percent?: number; paid: number }
interface MockExpense {
  id: string; title: string; date: string; createdAt: number; amountSubunits: number; currency: string;
  payerUserId: string; splitMode: string; splitVersion: number; createdBy: string; shares: MockShare[];
  participantIds: string[]; lineCount: number; categoryId?: string | null;
  taxSubunits?: number; tipSubunits?: number;
}

function evenShares(amount: number, ids: string[]): MockShare[] {
  const sorted = [...ids].sort();
  const base = Math.floor(amount / sorted.length);
  return sorted.map((id, i) => ({
    id: `sh-${Math.random().toString(36).slice(2)}`, userId: id,
    owedSubunits: base + (i < amount % sorted.length ? 1 : 0), exactSubunits: null, paid: 0,
  }));
}

const BILL_ID = 'gx-ramen';
const groupState = {
  expenses: [
    { id: BILL_ID, title: state.title, date: state.date, createdAt: 5, amountSubunits: billTotal(), currency: 'USD',
      payerUserId: state.payerUserId, splitMode: 'ITEMIZED', splitVersion: state.splitVersion, createdBy: 'u-andrew', shares: [],
      participantIds: state.participants, lineCount: state.items.length, taxSubunits: state.charges.tax, tipSubunits: state.charges.tip },
    { id: 'gx-taco', title: 'Taco night', date: '2026-11-23', createdAt: 4, amountSubunits: 6400, currency: 'USD',
      payerUserId: 'u-steve', splitMode: 'EVEN', splitVersion: 1, createdBy: 'u-steve',
      shares: evenShares(6400, ['u-steve', 'u-bob', 'u-mary']), participantIds: [], lineCount: 0 },
    { id: 'gx-groc', title: 'Groceries', date: '2026-11-21', createdAt: 3, amountSubunits: 9360, currency: 'USD',
      payerUserId: 'u-mary', splitMode: 'EVEN', splitVersion: 1, createdBy: 'u-mary',
      shares: evenShares(9360, ['u-mary', 'u-purity', 'u-mo', 'u-kim']), participantIds: [], lineCount: 0 },
    { id: 'gx-uber', title: 'Airport Uber', date: '2026-11-18', createdAt: 2, amountSubunits: 4960, currency: 'USD',
      payerUserId: 'u-andrew', splitMode: 'EVEN', splitVersion: 1, createdBy: 'u-andrew',
      shares: evenShares(4960, ['u-andrew', 'u-purity', 'u-mo', 'u-kim']), participantIds: [], lineCount: 0 },
    // Purity and Mary owe each other (Groceries the other way), so Balances shows the difference.
    { id: 'gx-coffee', title: 'Coffee run', date: '2026-11-17', createdAt: 1, amountSubunits: 1800, currency: 'USD',
      payerUserId: 'u-purity', splitMode: 'EVEN', splitVersion: 1, createdBy: 'u-purity',
      shares: evenShares(1800, ['u-purity', 'u-mary']), participantIds: [], lineCount: 0 },
  ] as MockExpense[],
  edits: [] as Array<{ id: string; expenseId: string; actorUserId: string; before: unknown; after: unknown; createdAt: number; undone: boolean; snapshot: MockExpense }>,
  payments: [] as Array<{
    id: string; fromUserId: string; toUserId: string; amountSubunits: number; currency: string; settledAt: number;
    paymentApp: string | null; createdBy: string; chainId: string; linkId?: string; applied: Array<{ expenseId: string; subunits: number }>;
    proof: { id: string; url: string; uploadedBy: string } | null;
  }>,
  comments: {} as Record<string, Array<{ id: string; userId: string; body: string; createdAt: number }>>,
  receipts: {} as Record<string, Array<{ id: string; url: string; mimeType: string }>>,
};

/** Stand-ins for a phone screenshot and a receipt photo, so the walkthrough has real images to open. */
function mockImage(label: string, sub: string, tint: string): string {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="300" height="420"><rect width="300" height="420" fill="#f6f8fb"/>`
    + `<circle cx="150" cy="140" r="34" fill="${tint}"/><text x="150" y="152" font-size="34" text-anchor="middle" fill="#fff">✓</text>`
    + `<text x="150" y="230" font-size="30" font-family="sans-serif" font-weight="700" text-anchor="middle" fill="#0b1220">${label}</text>`
    + `<text x="150" y="262" font-size="15" font-family="sans-serif" text-anchor="middle" fill="#5b6577">${sub}</text></svg>`;
  return `data:image/svg+xml;utf8,${encodeURIComponent(svg)}`;
}

// The Airport Uber: Purity paid her share back with a screenshot; Mo paid without one.
{
  const uber = groupState.expenses.find((e) => e.id === 'gx-uber')!;
  // In `?quick` Purity has not paid yet, so the partial-payment path is the one on screen.
  for (const [who, app, proof] of (QUICK ? [['u-mo', 'VENMO', false]] : [['u-purity', 'ZELLE', true], ['u-mo', 'VENMO', false]]) as Array<readonly [string, string, boolean]>) {
    const share = uber.shares.find((sh) => sh.userId === who)!;
    share.paid = share.owedSubunits;
    const id = `gp-${who}`;
    groupState.payments.push({
      id, fromUserId: who, toUserId: 'u-andrew', amountSubunits: share.owedSubunits, currency: 'USD',
      settledAt: Date.parse('2026-11-19T15:00:00'), paymentApp: app, createdBy: who, chainId: id,
      applied: [{ expenseId: 'gx-uber', subunits: share.owedSubunits }],
      proof: proof ? { id: `pf-${who}`, url: mockImage('$12.40', 'Sent to Andrew', '#16a34a'), uploadedBy: who } : null,
    });
  }
  groupState.receipts['gx-uber'] = [{ id: 'rc-uber', url: mockImage('$49.60', 'Uber receipt', '#0b1220'), mimeType: 'image/svg+xml' }];
  groupState.comments['gx-uber'] = [
    { id: 'cm-1', userId: 'u-andrew', body: 'Surge pricing, sorry', createdAt: Date.parse('2026-11-18T22:10:00') },
    { id: 'cm-2', userId: 'u-purity', body: 'Sent on Zelle, screenshot is attached', createdAt: Date.parse('2026-11-19T15:02:00') },
  ];
}

// Replay the first write result, attaching the current bill just as the edge action does.
const lineResults = new Map<string, { before: MockItem | null; after: MockItem | null; claims: Claim[]; shares: Share[] }>();
const editJournal = new Map<string, { payload: string; result: { ok: true; changed: boolean; splitVersion: number; editIds: string[]; expenseEditIds: string[]; addedItemIds: string[] } }>();
const addJournal = new Map<string, { payload: string; result: { ok: true; itemId: string; editId: string } }>();
let lastWrite = 0;
let forceStale = flag('stale') !== null;

function writeTime() {
  lastWrite = Math.max(Date.now(), lastWrite + 1);
  return lastWrite;
}

function billTotal() {
  const c = state.charges;
  return state.items.reduce((sum, i) => sum + i.line_total_subunits, 0) + c.tax + c.gratuity + c.other + c.tip - c.discount;
}

function expenseSnapshot(): ExpenseState {
  return { title: state.title, amount: billTotal(), payer: state.payerUserId, split_mode: 'ITEMIZED',
    date: state.date, category: state.categoryId, ...state.charges, shares: [] };
}

const expenseFields = ['title', 'date', 'category', 'payer', ...CHARGE_FIELDS] as const;
type ExpenseField = typeof expenseFields[number];
function changedFields(edit: GroupEdit): ExpenseField[] {
  return expenseFields.filter(key => edit.before[key] !== edit.after[key]);
}

function expenseChangedSince(edit: GroupEdit) {
  const now = expenseSnapshot();
  return !edit.undone && changedFields(edit).some(key => now[key] !== edit.after[key] ||
    state.webExpenseEdits.some(later => !later.undone && later.createdAt > edit.createdAt && changedFields(later).includes(key)));
}

function lineChangedSince(edit: BillChange) {
  if (edit.decision !== 'APPLIED') return false;
  const structural = (kind: EditKind) => kind === 'ADD' || kind === 'REMOVE';
  if (state.pendingEdits.some(later => later.item_id === edit.item_id && later.decision === 'APPLIED' &&
    later.proposed_at > edit.proposed_at &&
    (structural(later.kind) || structural(edit.kind) || (later.kind === 'RELABEL') === (edit.kind === 'RELABEL')))) return true;
  const current = state.items.find(i => i.id === edit.item_id);
  const after = lineResults.get(edit.id)?.after;
  if (edit.kind === 'REMOVE') return !!current;
  if (!current || !after) return true;
  if (edit.kind === 'RELABEL') return current.label !== after.label;
  return current.quantity !== after.quantity || current.line_total_subunits !== after.line_total_subunits ||
    (edit.kind === 'ADD' && current.label !== after.label);
}

function expenseEditsView(): GroupEdit[] {
  return state.webExpenseEdits.map(edit => {
    const changedSince = expenseChangedSince(edit);
    return { ...edit, changedSince, canUndo: !edit.undone && !changedSince };
  });
}

function billView(): BillResponse {
  if (QUICK) {
    const uber = groupState.expenses.find(e => e.id === 'gx-uber')!;
    return structuredClone({
      expense: { id: uber.id, title: uber.title, date: uber.date, categoryId: uber.categoryId ?? null, currency: 'USD',
        taxSubunits: 0, gratuitySubunits: 0, otherChargesSubunits: 0, tipSubunits: 0, tipSplitMode: 'EVEN',
        discountSubunits: 0, splitVersion: uber.splitVersion, amountSubunits: uber.amountSubunits },
      items: [], claims: [], shares: [], pendingEdits: [], webExpenseEdits: [], expenseHistory: [],
      fixedShares: uber.shares.map(sh => ({ userId: sh.userId, owedSubunits: sh.owedSubunits })),
      participants: uber.shares.map(sh => ({ userId: sh.userId, name: NAMES[sh.userId] ?? 'Someone', doneAt: null })),
      namesByUser: NAMES, payer: { userId: uber.payerUserId, name: NAMES[uber.payerUserId], app: null, handle: null },
    });
  }
  return structuredClone({
    expense: {
      id: BILL_ID, title: state.title, date: state.date, categoryId: state.categoryId, currency: 'USD',
      amountSubunits: billTotal(), taxSubunits: state.charges.tax, gratuitySubunits: state.charges.gratuity,
      otherChargesSubunits: state.charges.other, tipSubunits: state.charges.tip, tipSplitMode: 'EVEN',
      discountSubunits: state.charges.discount, splitVersion: state.splitVersion,
    },
    items: state.items, claims: state.claims, shares: state.shares,
    pendingEdits: state.pendingEdits.map(edit => {
      const changedSince = lineChangedSince(edit);
      return { ...edit, changedSince, canUndo: edit.decision === 'APPLIED' && !changedSince };
    }),
    webExpenseEdits: expenseEditsView(), expenseHistory: state.expenseHistory,
    groupMembers: Object.entries(NAMES).map(([userId, name]) => ({ userId, name })),
    participants: state.participants.map(userId => ({ userId, name: NAMES[userId] ?? 'Someone', doneAt: userId === state.me ? state.doneAt : null })),
    namesByUser: NAMES,
    payer: { userId: state.payerUserId, name: NAMES[state.payerUserId] ?? null,
      app: state.payerUserId === 'u-andrew' ? 'venmo' : null, handle: state.payerUserId === 'u-andrew' ? '@andrew-chelimo' : null },
  });
}

function checkBillScope(body: Record<string, unknown>) {
  if (body.expenseId != null && body.expenseId !== (QUICK ? 'gx-uber' : BILL_ID)) fail('GONE', 404);
  if (body.expenseId != null && (!state.me || !body.sessionToken)) fail('SESSION_REQUIRED', 401);
}

function requireBillWriter(body: Record<string, unknown>) {
  checkBillScope(body);
  if (!state.me || !body.sessionToken) fail('SESSION_REQUIRED', 401);
}

function matchesServings(itemId: string, expected: ServingSnapshot) {
  const line = buildLines({ bill: billView(), myUserId: state.me, perItemByUser: {}, itemStatus: {} }).find(l => l.itemId === itemId);
  if (!line) return false;
  const canonical = (slots: string[][]) => JSON.stringify(slots.filter(s => s.length).map(s => [...new Set(s)].sort().join(',')).sort());
  const current = servingSnapshot(line);
  return expected.quantity === current.quantity && canonical(expected.slots) === canonical(current.slots);
}

function deleteLine(id: string) {
  state.items = state.items.filter(i => i.id !== id);
  state.claims = state.claims.filter(c => c.item_id !== id);
  state.shares = state.shares.filter(s => s.item_id !== id);
}

function applyLine(kind: EditKind, before: MockItem | undefined, input: Pick<MockItem, 'label' | 'quantity' | 'line_total_subunits'>,
  actor: string, at: number, requestId: string | null): BillChange {
  const itemId = before?.id ?? nextId('i');
  let after: MockItem | null;
  if (kind === 'ADD') {
    after = { ...input, id: itemId, sort_order: Math.max(0, ...state.items.map(i => i.sort_order)) + 1 };
    state.items.push(after);
  } else if (kind === 'REMOVE') {
    after = null;
  } else {
    after = kind === 'RELABEL' ? { ...before!, label: input.label } :
      { ...before!, quantity: input.quantity, line_total_subunits: input.line_total_subunits };
    state.items = state.items.map(i => i.id === itemId ? after! : i);
  }
  const moneyChanged = kind === 'ADD' || kind === 'REPRICE' || kind === 'REQUANTITY';
  const edit: BillChange = {
    id: nextId('pe'), item_id: itemId, kind, proposed_by: actor, proposed_at: at, decided_by: actor,
    decided_at: at, decision: 'APPLIED', request_id: requestId,
    proposed_label: kind === 'ADD' || kind === 'RELABEL' ? after!.label : null,
    proposed_quantity: kind === 'ADD' || kind === 'REQUANTITY' ? after!.quantity : null,
    proposed_unit_price_subunits: moneyChanged ? Math.round(after!.line_total_subunits / after!.quantity) : null,
    proposed_line_total_subunits: moneyChanged ? after!.line_total_subunits : null,
    previous_label: before?.label ?? null, previous_quantity: before?.quantity ?? null,
    previous_unit_price_subunits: before ? Math.round(before.line_total_subunits / before.quantity) : null,
    previous_line_total_subunits: before?.line_total_subunits ?? null,
  };
  lineResults.set(edit.id, {
    before: before ? { ...before } : null, after: after ? { ...after } : null,
    claims: kind === 'REMOVE' ? state.claims.filter(c => c.item_id === itemId) : [],
    shares: kind === 'REMOVE' ? state.shares.filter(s => s.item_id === itemId) : [],
  });
  if (kind === 'REMOVE') deleteLine(itemId);
  state.pendingEdits.push(edit);
  return edit;
}

function setExpenseField(key: ExpenseField, value: string | number | null) {
  switch (key) {
    case 'title': state.title = value as string; break;
    case 'date': state.date = value as string; break;
    case 'category': state.categoryId = value as string | null; break;
    case 'payer': state.payerUserId = value as string; break;
    default: state.charges[key] = value as number;
  }
}

function recordExpenseField(key: ExpenseField, value: string | number | null, actor: string, at: number, requestId: string | null) {
  const before = expenseSnapshot();
  setExpenseField(key, value);
  const edit: GroupEdit = {
    id: nextId('ge'), expenseId: BILL_ID, actorUserId: actor, before, after: expenseSnapshot(),
    createdAt: at, undone: false, undoneByUserId: null, undoneAt: null, requestId,
  };
  state.webExpenseEdits.push(edit);
  return edit.id;
}

// Three distinct sources, already applied to the fixture's canonical rows.
{
  const at = writeTime() - 3000;
  const juice = state.items.find(i => i.id === 'i-juice')!;
  applyLine('REPRICE', { ...juice, line_total_subunits: 400 }, juice, 'u-mary', at, null);
  state.title = 'Tuk Tuk';
  recordExpenseField('title', 'Tuk Tuk Kitchen', 'u-bob', at + 1000, null);
  state.expenseHistory.push({ id: 'app-edit-1', actorUserId: 'u-andrew', createdAt: at + 2000, kind: 'EDITED' });
}

function refusal(reason: BillEditRefusal, detail: string | null = null) {
  return { ok: false as const, reason, detail, bill: billView() };
}

function requestKey(body: Record<string, unknown>) {
  if (typeof body.requestId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(body.requestId)) fail('BAD_REQUEST', 400);
  return JSON.stringify([state.me, body.requestId]);
}

// JSONB comparison ignores object-key ordering; normalize it here as well.
function payloadKey(value: unknown) {
  return JSON.stringify(value, (_key, item: unknown) => {
    if (item && typeof item === 'object' && !Array.isArray(item))
      return Object.fromEntries(Object.entries(item).sort(([a], [b]) => a.localeCompare(b)));
    return item;
  });
}

function linePrice(line: BillLineEdit, before?: MockItem) {
  const quantity = line.quantity ?? before?.quantity ?? 0;
  const total = line.lineTotalSubunits ?? (line.unitSubunits !== undefined ? line.unitSubunits * quantity : before?.line_total_subunits);
  return { quantity, total };
}

function validLine(line: BillLineEdit) {
  if (!['add', 'edit', 'remove'].includes(line.op)) return false;
  if (line.op === 'remove') return typeof line.itemId === 'string';
  if (line.op === 'add' && (typeof line.label !== 'string' || line.quantity === undefined || (line.unitSubunits === undefined && line.lineTotalSubunits === undefined))) return false;
  if (line.op === 'edit' && (typeof line.itemId !== 'string' || !line.base ||
    !['label', 'quantity', 'lineTotalSubunits', 'unitSubunits'].some(k => k in line))) return false;
  if (line.label !== undefined && (typeof line.label !== 'string' || !line.label.trim())) return false;
  if (line.quantity !== undefined && (!Number.isSafeInteger(line.quantity) || line.quantity < 1)) return false;
  return [line.unitSubunits, line.lineTotalSubunits].every(v => v === undefined || (Number.isSafeInteger(v) && v >= 0));
}

function editBillOnce(body: Record<string, unknown>) {
  const key = requestKey(body);
  const request = body as unknown as BillEditRequest;
  const details = request.details ?? {};
  const charges = request.charges ?? {};
  const lines = request.lines ?? [];
  const payload = payloadKey([request.baseSplitVersion, details, charges, lines]);
  const rejected = (reason: BillEditRefusal, detail?: string) => ({ ...refusal(reason, detail), conflicts: [], current: null });
  if (QUICK) return rejected('UNSUPPORTED');
  const replay = editJournal.get(key);
  if (replay) return replay.payload === payload ? { ...replay.result, bill: billView() } : rejected('REQUEST_REUSED');

  if (!Array.isArray(lines) || lines.length > 400 || !lines.every(validLine) ||
    Object.keys(details).some(k => !DETAIL_FIELDS.includes(k as keyof BillDetailsFields)) ||
    Object.keys(charges).some(k => !CHARGE_FIELDS.includes(k as keyof BillChargeFields))) return rejected('INVALID', 'Check the changes');
  const edited = lines.filter(l => l.op !== 'add');
  if (new Set(edited.map(l => l.itemId)).size !== edited.length) return rejected('INVALID', 'An item is listed twice');
  for (const field of DETAIL_FIELDS) {
    const change = details[field];
    if (!change) continue;
    if (field === 'title' && (typeof change.value !== 'string' || !change.value.trim())) return rejected('INVALID', 'Add a title');
    if (field === 'date' && (typeof change.value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(change.value))) return rejected('INVALID', 'Pick a valid date');
    if (field === 'categoryId' && change.value !== null && typeof change.value !== 'string') return rejected('INVALID', 'Pick a category');
    if (field === 'payerId' && !state.participants.includes(change.value as string)) return rejected('NOT_A_MEMBER');
  }
  for (const field of CHARGE_FIELDS) {
    const change = charges[field];
    if (change && (!Number.isSafeInteger(change.value) || !Number.isSafeInteger(change.base) || change.value < 0)) return rejected('INVALID', 'Charges must be nonnegative amounts');
  }
  if ((details.payerId || Object.keys(charges).length || lines.length) && !Number.isSafeInteger(request.baseSplitVersion))
    return rejected('INVALID', 'A split version is required');

  // One concurrent web edit, so the next save exercises a real rebase and the history card updates.
  const forced = forceStale;
  if (forced) {
    forceStale = false;
    recordExpenseField('tip', state.charges.tip + 100, 'u-mary', writeTime(), null);
    state.splitVersion++;
  }
  const current = billSnapshot(billView());
  const conflicts: string[] = [];
  if (details.payerId && details.payerId.base !== current.details.payerId) conflicts.push('details.payerId');
  for (const field of CHARGE_FIELDS) if (charges[field] && charges[field]!.base !== current.charges[field]) conflicts.push('charges.' + field);
  if (forced && !conflicts.includes('charges.tip')) conflicts.push('charges.tip');
  for (const line of edited) {
    const now = current.lines.find(i => i.itemId === line.itemId);
    const prefix = 'line.' + line.itemId;
    if (!now) { conflicts.push(prefix); continue; }
    const fields = ['label', 'quantity', 'lineTotalSubunits'] as const;
    if (line.op === 'remove') {
      if (fields.some(f => line.base?.[f] !== undefined && line.base[f] !== now[f])) conflicts.push(prefix);
    } else {
      for (const f of fields) {
        if (line[f] !== undefined || (f === 'lineTotalSubunits' && line.unitSubunits !== undefined)) {
          if (line.base?.[f] === undefined) return rejected('INVALID', 'An edited item needs the values it was read with');
          if (line.base[f] !== now[f]) conflicts.push(prefix + '.' + f);
        }
      }
    }
  }
  if (conflicts.length) {
    const latest = [...state.pendingEdits.map(e => ({ at: e.decided_at ?? e.proposed_at, actor: e.decided_by ?? e.proposed_by })),
      ...state.webExpenseEdits.map(e => ({ at: e.undoneAt ?? e.createdAt, actor: e.undoneByUserId ?? e.actorUserId })),
      ...state.expenseHistory.map(e => ({ at: e.createdAt, actor: e.actorUserId }))].sort((a, b) => b.at - a.at)[0];
    return { ok: false, reason: 'STALE', detail: null, conflicts, current: { ...current, actorName: NAMES[latest?.actor ?? ''] ?? 'Someone' }, bill: billView() };
  }
  if (state.items.length + lines.filter(l => l.op === 'add').length - lines.filter(l => l.op === 'remove').length > 200)
    return rejected('INVALID', 'This bill has the most items it can hold');
  for (const line of lines.filter(l => l.op !== 'remove')) {
    const { total } = linePrice(line, state.items.find(i => i.id === line.itemId));
    if (!Number.isSafeInteger(total) || total! < 0) return rejected('INVALID', 'Add what each item cost');
  }

  const payer = details.payerId as { value: string | null; voidPaymentIds?: string[] } | undefined;
  if (payer && payer.value !== current.details.payerId && state.myPayments.length) {
    if (state.myPayments.some(p => !payer.voidPaymentIds?.includes(p.id))) {
      return { ok: false, reason: 'PAYMENTS', detail: null, bill: billView(), payments: state.myPayments.map(p => ({
        ids: [p.id], fromUserId: state.me!, toUserId: state.payerUserId, amountSubunits: p.amountSubunits, currency: 'USD',
        app: p.app, settledAt: p.settledAt, alsoFor: [],
      })) };
    }
    state.myPayments = [];
  }

  const at = writeTime();
  const actor = state.me!;
  const requestId = String(body.requestId);
  const editIds: string[] = [], expenseEditIds: string[] = [], addedItemIds: string[] = [];
  let moneyChanged = false;
  const detailMap = { title: 'title', date: 'date', categoryId: 'category', payerId: 'payer' } as const;
  for (const field of DETAIL_FIELDS) {
    const change = details[field];
    if (!change || current.details[field] === change.value) continue;
    const value = field === 'title' ? String(change.value).trim().slice(0, 80) : change.value;
    expenseEditIds.push(recordExpenseField(detailMap[field], value, actor, at, requestId));
    moneyChanged ||= field === 'payerId';
  }
  for (const field of CHARGE_FIELDS) {
    const change = charges[field];
    if (!change || current.charges[field] === change.value) continue;
    expenseEditIds.push(recordExpenseField(field, change.value, actor, at, requestId));
    moneyChanged = true;
  }
  for (const line of lines) {
    let before = state.items.find(i => i.id === line.itemId);
    const { quantity, total } = linePrice(line, before);
    const input = { label: line.label?.trim().slice(0, 80) ?? before?.label ?? '', quantity, line_total_subunits: total ?? 0 };
    if (line.op === 'add' || line.op === 'remove') {
      const edit = applyLine(line.op === 'add' ? 'ADD' : 'REMOVE', before, input, actor, at, requestId);
      editIds.push(edit.id);
      if (line.op === 'add') addedItemIds.push(edit.item_id!);
      moneyChanged = true;
    } else {
      if (input.label !== before!.label) {
        editIds.push(applyLine('RELABEL', before, input, actor, at, requestId).id);
        before = state.items.find(i => i.id === line.itemId);
      }
      if (quantity !== before!.quantity || total !== before!.line_total_subunits) {
        editIds.push(applyLine(quantity !== before!.quantity ? 'REQUANTITY' : 'REPRICE', before, input, actor, at, requestId).id);
        moneyChanged = true;
      }
    }
  }
  if (moneyChanged) state.splitVersion++;
  const result = { ok: true as const, changed: editIds.length + expenseEditIds.length > 0, splitVersion: state.splitVersion, editIds, expenseEditIds, addedItemIds };
  editJournal.set(key, { payload, result });
  return { ...result, bill: billView() };
}

function addLineOnce(body: Record<string, unknown>) {
  const key = requestKey(body);
  if (QUICK) fail('GONE', 404);
  const line = { op: 'add', label: body.label, quantity: body.quantity, unitSubunits: body.unitSubunits, lineTotalSubunits: body.lineTotalSubunits } as BillLineEdit;
  const payload = payloadKey([line.label, line.quantity, line.unitSubunits, line.lineTotalSubunits]);
  const replay = addJournal.get(key);
  if (replay) return replay.payload === payload ? { ...replay.result, bill: billView() } : refusal('REQUEST_REUSED');
  const { quantity, total } = linePrice(line);
  if (!validLine(line) || !Number.isSafeInteger(total)) return refusal('INVALID', 'Add a name, quantity and price');
  if (state.items.length >= 200) return refusal('INVALID', 'This bill has the most items it can hold');
  const edit = applyLine('ADD', undefined, { label: line.label!.trim().slice(0, 80), quantity, line_total_subunits: total! }, state.me!, writeTime(), String(body.requestId));
  state.splitVersion++;
  const result = { ok: true as const, itemId: edit.item_id!, editId: edit.id };
  addJournal.set(key, { payload, result });
  return { ...result, bill: billView() };
}

function undoBillEdit(body: Record<string, unknown>) {
  const line = state.pendingEdits.find(e => e.id === body.editId);
  const field = state.webExpenseEdits.find(e => e.id === body.editId);
  if (!line && !field) fail('BAD_REQUEST', 400);
  const done = (changed: boolean) => ({ ok: true, changed, bill: billView() });
  const changed = () => ({ ok: false, reason: 'CHANGED_SINCE', changed: false, bill: billView() });
  if (line) {
    if (body.expected && !matchesServings(line.item_id!, body.expected as ServingSnapshot))
      return { ok: false, stale: true, reason: 'STALE', changed: false, bill: billView() };
    if (line.decision !== 'APPLIED') return done(false);
    if (lineChangedSince(line)) return changed();
    const saved = lineResults.get(line.id)!;
    if (line.kind === 'ADD') deleteLine(line.item_id!);
    else if (line.kind === 'REMOVE') {
      state.items.push(saved.before!);
      state.items.sort((a, b) => a.sort_order - b.sort_order);
      state.claims.push(...saved.claims);
      state.shares.push(...saved.shares);
    } else {
      state.items = state.items.map(i => i.id !== line.item_id ? i :
        line.kind === 'RELABEL' ? { ...i, label: saved.before!.label } :
          { ...i, quantity: saved.before!.quantity, line_total_subunits: saved.before!.line_total_subunits });
    }
    line.decision = 'UNDONE'; line.decided_at = writeTime(); line.decided_by = state.me;
    state.splitVersion++;
  } else if (field) {
    if (field.undone) return done(false);
    if (expenseChangedSince(field)) return changed();
    const keys = changedFields(field);
    for (const key of keys) setExpenseField(key, field.before[key] ?? null);
    field.undone = true; field.undoneAt = writeTime(); field.undoneByUserId = state.me;
    if (keys.some(key => !['title', 'date', 'category'].includes(key))) state.splitVersion++;
  }
  return done(true);
}

function snapshotOf(e: MockExpense) {
  return {
    title: e.title, amount: e.amountSubunits, payer: e.payerUserId, split_mode: e.splitMode,
    date: e.date, category: e.categoryId ?? null, tax: e.taxSubunits ?? 0, tip: e.tipSubunits ?? 0,
    shares: e.shares.map((s) => ({ id: s.id, user_id: s.userId, owed: s.owedSubunits, exact: s.exactSubunits })),
  };
}

function groupView(me: string, billOnly = false) {
  // The group expense and its bill link refer to the same mutable fixture.
  const bill = groupState.expenses.find(e => e.id === BILL_ID)!;
  Object.assign(bill, {
    title: state.title, date: state.date, categoryId: state.categoryId, payerUserId: state.payerUserId,
    amountSubunits: billTotal(), splitVersion: state.splitVersion, participantIds: state.participants,
    lineCount: state.items.length, taxSubunits: state.charges.tax, tipSubunits: state.charges.tip,
  });
  // Like the server, the bill's shares follow its picks: a balance read right after one already has it.
  const owed = splitBill(toSplitInput(billView())).owedByUser;
  bill.shares = Object.entries(owed).filter(([, amount]) => amount > 0).map(([userId, owedSubunits]) => ({
    id: `sh-ramen-${userId}`, userId, owedSubunits, exactSubunits: null,
    paid: bill.shares.find((s) => s.userId === userId)?.paid ?? 0,
  }));
  const iClaimed = [...state.claims, ...state.shares].some((c) => c.user_id === me);
  return {
    header: { groupName: 'Tulum trip', emoji: '🏝️', baseCurrency: 'USD' },
    me: { userId: me, name: NAMES[me] ?? 'You' },
    readOnly: false,
    billTokens: Object.fromEntries(
      groupState.expenses
        .filter((e) => e.splitMode === 'ITEMIZED' && e.participantIds.includes(me))
        .map((e) => [e.id, 'mockmockmockmock']),
    ),
    members: Object.entries(NAMES).map(([userId, name]) => ({ userId, name, isPlaceholder: userId !== 'u-andrew' })),
    // A bill link's group view is that one bill (web-claim's `onlyExpenseId`).
    expenses: groupState.expenses.filter((e) => (billOnly ? e.id === 'gx-ramen' : !QUICK || e.id === 'gx-uber')).map((e) => ({
      payerOutsideName: null, categoryId: null, ...e, iClaimed: e.id === BILL_ID && iClaimed, iAmDone: e.id === BILL_ID && state.doneAt !== null,
      receipts: groupState.receipts[e.id] ?? [], comments: groupState.comments[e.id] ?? [],
      shares: e.shares.map((s) => ({ userId: s.userId, owedSubunits: s.owedSubunits, exactSubunits: s.exactSubunits, percent: s.percent ?? null,
        remainingSubunits: s.userId === e.payerUserId ? 0 : s.owedSubunits - s.paid })),
    })),
    payments: [...groupState.payments].sort((a, b) => b.settledAt - a.settledAt),
    edits: [...groupState.edits.map(({ snapshot: _s, ...rest }) => rest), ...expenseEditsView()],
  };
}

function peopleIds(
  people: Array<{ userId?: string; newName?: string; exactSubunits?: number; percent?: number }>,
): Array<{ id: string; exact?: number; percent?: number }> {
  return people.map((p) => {
    let id = p.userId;
    if (!id && p.newName) {
      id = `u-${p.newName.toLowerCase()}`;
      NAMES[id] = p.newName;
    }
    return { id: id!, exact: p.exactSubunits, percent: p.percent };
  });
}

function sharesFor(mode: string, amount: number, people: Array<{ id: string; exact?: number; percent?: number }>): MockShare[] {
  if (mode === 'PERCENT') {
    const owed = allocate(amount, people.map((p) => [p.id, Math.round((p.percent ?? 0) * 10_000)] as const));
    return people.map((p) => ({ id: `sh-${Math.random().toString(36).slice(2)}`, userId: p.id, owedSubunits: owed[p.id], exactSubunits: null, percent: p.percent ?? 0, paid: 0 }));
  }
  if (mode === 'EXACT') {
    return people.map((p) => ({ id: `sh-${Math.random().toString(36).slice(2)}`, userId: p.id, owedSubunits: p.exact ?? 0, exactSubunits: p.exact ?? 0, paid: 0 }));
  }
  return evenShares(amount, people.map((p) => p.id));
}

export function installMockTransport(): void {
  const as = flag('as');
  const forced = flag('state');
  const home = flag('home');
  if (as === 'purity' || ['none', 'some', 'done', 'paid', 'payer'].includes(home ?? '')) {
    // A returning guest on the invite page has this browser's session stored, as after a real join.
    const invite = location.pathname.match(/^\/j\/([^/]+)/)?.[1];
    if (invite) saveInviteSession(invite, 'Tulum trip', 'mock-session');
    // And on a bill link, so "Viewing as" and Back can let go of the name as they do for a real guest.
    const bill = location.pathname.match(/^\/[bs]\/([^/]+)/)?.[1] ?? new URLSearchParams(location.search).get('b');
    if (bill) saveSessionToken(bill, header().groupName, 'mock-session');
    state.me = home === 'payer' ? 'u-andrew' : 'u-purity';
    ensureParticipant(state.me);
    if (!QUICK && ['some', 'done', 'paid'].includes(home ?? '')) {
      state.claims.push({ id: 'mine', item_id: 'i-juice', user_id: state.me, quantity: 1 });
      if (home === 'done') {
        for (const item of state.items) {
          const taken = state.claims.filter(c => c.item_id === item.id).reduce((sum, c) => sum + c.quantity, 0);
          if (taken < item.quantity) state.claims.push({ id: nextId('claim'), item_id: item.id, user_id: 'u-mary', quantity: item.quantity - taken });
        }
      }
      if (home === 'paid') {
        const amount = splitBill(toSplitInput(billView())).owedByUser[state.me] ?? 0;
        state.myPayments.push({ id: 'paid', amountSubunits: amount, hereSubunits: amount, app: null, settledAt: Date.now() });
      }
    }
  }
  if (flag('owed') !== null) {
    groupState.expenses.push({ id: 'gx-hotel', title: 'Hotel', date: '2026-11-16', createdAt: 0, amountSubunits: 14480, currency: 'USD',
      payerUserId: 'u-purity', splitMode: 'EVEN', splitVersion: 1, createdBy: 'u-purity',
      shares: evenShares(14480, ['u-purity', 'u-andrew']), participantIds: [], lineCount: 0 });
  }
  // `&home=many`: "Your groups" with more than this group on it: the mock bill, a one-time split, and a group
  // whose link was since revoked (its name remembered from an earlier visit).
  if (flag('home') === 'many') {
    saveSessionToken('mockmockmockmock', 'Tuk Tuk Kitchen', 'mock-session');
    saveSessionToken('mockquickquickqk', 'Quick', 'mock-session');
    saveSessionToken('mockgonegonegone', 'Gone', 'mock-session');
    rememberLink('mockgonegonegone', { version: 1, name: "Dad's 60th", emoji: '🎂' });
  }

  // The doorbell's stand-in: every write moves it, and `bill` / `group-view` carry it, as on the server.
  let version = 1;
  const READS = new Set(['home', 'bill', 'group-view', 'payments', 'resolve', 'invite-resolve', 'invite-preview']);
  setTransport(async (action, body) => {
    // `?latency=1500` slows every call, to watch the page under a slow connection.
    await new Promise((r) => setTimeout(r, Number(flag('latency') ?? 140)));
    if (forced === 'expired') fail('EXPIRED', 410);
    if (forced === 'gone') fail('GONE', 404);
    if (action === 'version') return { version };
    // `?failsave` refuses every serving save, to see the page put a tap back and say so.
    if (action === 'servings' && flag('failsave') !== null) fail('NETWORK', 0);
    const billWrite = ['bill-edit-once', 'add-line-once', 'undo'].includes(action);
    const seqBefore = state.seq;
    if (!READS.has(action) && !billWrite) version++;
    if (['payments', 'pay-once', 'payment'].includes(action) && state.me) {
      const bill = await route('bill', body) as BillResponse;
      state.myOwedSubunits = bill.fixedShares?.find((s) => s.userId === state.me)?.owedSubunits
        ?? splitBill(toSplitInput(bill)).owedByUser[state.me] ?? 0;
    }
    const res = await route(action, body);
    // A replay or refusal does not ring the doorbell. A forced stale response includes Mary's write.
    if (billWrite && (state.seq !== seqBefore || (action === 'undo' && (res as { changed?: boolean }).changed))) version++;
    if ((action === 'bill' || action === 'group-view') && res && typeof res === 'object') return { ...res, version };
    if (action === 'servings' && (res as { ok?: boolean }).ok) return { ok: true, bill: { ...billView(), version } };
    if (res && typeof res === 'object' && 'bill' in res) return { ...res, bill: { ...(res.bill as object), version } };
    return res;
  });

  async function route(action: string, body: Record<string, unknown>): Promise<unknown> {
    switch (action) {
      case 'home': {
        // Canned rows, one per link the page sent; the real numbers come from `web-claim` `home`.
        const rows: Record<string, unknown> = {
          mockmockmockmock: {
            ok: true, groupId: 'g-ramen', kind: 'bill', quick: false, groupName: 'Tuk Tuk Kitchen', emoji: '🍜',
            memberCount: 6, expenseCount: 1, billTitle: 'Ramen night', payerName: 'Andrew',
            iOwe: [{ currency: 'USD', subunits: 953 }], owedToMe: [], version: 3,
          },
          mockquickquickqk: {
            ok: true, groupId: 'g-quick', kind: 'bill', quick: true, groupName: 'Quick', emoji: '',
            memberCount: 3, expenseCount: 1, billTitle: 'Taxi to the airport', payerName: 'Mary',
            iOwe: [], owedToMe: [], version: 2,
          },
          mockgonegonegone: { ok: false, reason: 'gone' },
        };
        const entries = ((body.entries ?? []) as Array<{ token: string }>).map((e) =>
          rows[e.token]
            ? { token: e.token, ...(rows[e.token] as object) }
            : {
                token: e.token, ok: true, groupId: 'g-tulum', kind: 'group', quick: false, groupName: 'Tulum trip',
                emoji: '🏝️', memberCount: 5, expenseCount: 4, billTitle: null, payerName: null,
                iOwe: [{ currency: 'USD', subunits: 6000 }], owedToMe: [{ currency: 'USD', subunits: 1240 }], version: 9,
              },
        );
        return { entries };
      }

      case 'invite-preview':
        return { groupName: 'Tulum trip' };

      case 'invite-resolve': {
        const header = { groupName: 'Tulum trip', emoji: '🏝️', memberCount: 5, memberNames: ['Andrew', 'Mary', 'Bob', 'Steve'] };
        // Like the server, welcome back needs this browser's session: "Viewing as" forgets it and must land on
        // "Who are you?".
        if (state.me && body.sessionToken) {
          return { state: 'welcome_back', header, identity: { userId: state.me, name: NAMES[state.me] } };
        }
        state.me = null;
        if (as === 'new') return { state: 'name_entry', header };
        return {
          state: 'pick_name',
          header,
          candidates: [
            { userId: 'u-andrew', name: 'Andrew', evidence: [{ title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240, currency: 'USD' }] },
            { userId: 'u-purity', name: 'Purity', evidence: [{ title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240, currency: 'USD' }] },
            { userId: 'u-mo', name: 'Mo', evidence: [] },
          ],
        };
      }

      case 'invite-name': {
        const name = String(body.name ?? '').trim();
        if (Object.values(NAMES).some((n) => n.toLowerCase() === name.toLowerCase())) {
          return { blocked: true, suggestions: [`${name} 2`, `${name} 3`] };
        }
        if (!body.force && name.toLowerCase().startsWith('purit')) {
          return { suggestion: { userId: 'u-purity', name: 'Purity', evidence: [{ title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240, currency: 'USD' }] } };
        }
        state.me = 'u-new';
        NAMES['u-new'] = name;
        return { created: true, userId: 'u-new', name, sessionToken: 'mock-session' };
      }

      case 'invite-claim': {
        const id = String(body.placeholderUserId);
        state.me = id;
        return { won: true, sessionToken: 'mock-session', userId: id, name: NAMES[id] };
      }

      case 'resolve': {
        // Like the server: no session token means "who are you?", even if this browser has a name.
        if (state.me && body.sessionToken) {
          return { state: 'welcome_back', header: header(), identity: { userId: state.me, name: NAMES[state.me] } };
        }
        if (as === 'new') return { state: 'name_entry', header: header() };
        return {
          state: 'pick_name',
          header: header(),
          candidates: [
            { userId: 'u-andrew', name: 'Andrew', evidence: [{ title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240, currency: 'USD' }] },
            {
              userId: 'u-purity',
              name: 'Purity',
              evidence: [
                { title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240 },
                { title: 'Groceries', date: '2026-07-21', amountSubunits: 810 },
              ],
            },
            {
              userId: 'u-mo',
              name: 'Mo',
              evidence: [{ title: 'Airport Uber', date: '2026-07-28', amountSubunits: 1240 }],
            },
          ],
        };
      }

      case 'name': {
        const name = String(body.name ?? '').trim();
        if (Object.values(NAMES).some((n) => n.toLowerCase() === name.toLowerCase())) {
          return { blocked: true, suggestions: [`${name} 2`, `${name} L`, `${name} D`] };
        }
        const userId = nextId('u');
        NAMES[userId] = name;
        ensureParticipant(userId);
        state.me = userId;
        return { created: true, userId, sessionToken: 'mock-session', header: header() };
      }

      case 'claim-placeholder': {
        const userId = String(body.placeholderUserId);
        state.me = userId;
        ensureParticipant(userId);
        return { won: true, sessionToken: 'mock-session', userId, name: NAMES[userId], header: header() };
      }

      case 'bill':
        checkBillScope(body);
        return billView();

      case 'claim': {
        const itemId = String(body.itemId);
        const quantity = Number(body.quantity ?? 0);
        state.claims = state.claims.filter((c) => !(c.item_id === itemId && c.user_id === state.me));
        if (quantity > 0) {
          state.claims.push({ id: nextId('c'), item_id: itemId, user_id: state.me!, quantity });
        }
        return { ok: true };
      }

      case 'join': {
        const pid = joinPortion(String(body.itemId), state.me!, (body.portionId as string | null) ?? null);
        return { ok: true, portionId: pid, quantity: 1, members: [] };
      }

      case 'share': {
        const itemId = String(body.itemId);
        const ids = [state.me!, ...((body.memberUserIds as string[]) ?? [])];
        let pid: string | null = null;
        for (const userId of ids) pid = joinPortion(itemId, userId, pid);
        return { ok: true, portionId: pid, members: ids };
      }

      case 'bill-person-add': {
        requireBillWriter(body);
        let userId = String(body.userId ?? '');
        if (userId) {
          if (!Object.hasOwn(NAMES, userId)) return { ok: false, reason: 'NOT_IN_GROUP' };
        } else {
          const name = String(body.name ?? '').trim().replace(/\s+/g, ' ');
          if (!name) fail('BAD_REQUEST', 400);
          const match = Object.entries(NAMES).find(([, n]) => n.toLowerCase() === name.toLowerCase());
          if (match) return { ok: false, reason: 'NAME_TAKEN', userId: match[0], name: match[1] };
          userId = nextId('u');
          NAMES[userId] = name;
        }
        ensureParticipant(userId);
        return { ok: true, userId, bill: billView() };
      }
      case 'servings': {
        requireBillWriter(body);
        if (body.expected && !matchesServings(String(body.itemId), body.expected as ServingSnapshot)) {
          return { ok: false, stale: true, reason: 'STALE', bill: billView() };
        }
        // `set_web_item_servings`: tombstone the line, then one quantity-1 portion per non-empty serving.
        const itemId = String(body.itemId);
        const servings = body.servings as string[][];
        state.claims = state.claims.filter((c) => c.item_id !== itemId);
        state.shares = state.shares.filter((s) => s.item_id !== itemId);
        servings.forEach((members, i) => {
          for (const uid of new Set(members)) {
            state.shares.push({
              id: nextId('s'),
              item_id: itemId,
              user_id: uid,
              portion_id: `${itemId}__slot${i}`,
              quantity: 1,
              added_by: state.me,
            });
          }
        });
        return { ok: true };
      }

      case 'leave': {
        const itemId = String(body.itemId);
        state.claims = state.claims.filter((c) => !(c.item_id === itemId && c.user_id === state.me));
        state.shares = state.shares.filter((s) => !(s.item_id === itemId && s.user_id === state.me));
        return { ok: true };
      }

      case 'bill-edit-once':
        requireBillWriter(body);
        return editBillOnce(body);

      case 'add-line-once':
        requireBillWriter(body);
        return addLineOnce(body);

      case 'add-once':
      case 'edit': {
        requireBillWriter(body);
        const kind = body.kind as EditKind;
        const before = state.items.find(i => i.id === body.itemId);
        if (body.expected && !matchesServings(String(body.itemId), body.expected as ServingSnapshot)) {
          return { ok: false, stale: true, reason: 'STALE', bill: billView() };
        }
        const quantity = Math.max(Number(body.quantity ?? before?.quantity ?? 1), 1);
        // A checked quantity edit ("Make it N servings again") keeps the line total, as the server does.
        const total = body.expected && kind === 'REQUANTITY' && body.unitPriceSubunits == null
          ? before?.line_total_subunits ?? 0
          : Number(body.unitPriceSubunits ?? Math.round((before?.line_total_subunits ?? 0) / (before?.quantity ?? 1))) * quantity;
        if (kind !== 'ADD' && !before) fail('BAD_REQUEST', 400);
        const { id: editId, item_id: itemId } = applyLine(kind, before, {
          label: String(body.label ?? before?.label ?? 'Item'), quantity, line_total_subunits: total,
        }, state.me!, writeTime(), null);
        if (kind === 'ADD') state.claims.push({ id: nextId('c'), item_id: itemId!, user_id: state.me!, quantity });
        state.splitVersion++;
        return { ok: true, editId, itemId };
      }

      case 'undo':
        requireBillWriter(body);
        return undoBillEdit(body);

      case 'payer': {
        // E25: a base that is behind canonical loses and is told who the payer is. `?mock&race=payer`
        // forces that branch, because it is otherwise unreachable with one browser.
        const base = Number(body.baseSplitVersion ?? 0);
        if (flag('race') === 'payer' || base < state.splitVersion) {
          return {
            ok: false, stale: true,
            payerUserId: state.payerUserId, payerName: NAMES[state.payerUserId] ?? null,
            splitVersion: state.splitVersion,
          };
        }
        state.payerUserId = String(body.userId);
        state.splitVersion += 1;
        return {
          ok: true, stale: false,
          payerUserId: state.payerUserId, payerName: NAMES[state.payerUserId] ?? null,
          splitVersion: state.splitVersion,
        };
      }

      case 'payments':
        return paymentsView();

      case 'pay-once': {
        const amount = Number(body.amountSubunits);
        const room = paymentsView().remainingSubunits;
        if (!(amount > 0) || amount > room) {
          return { ok: false, reason: 'ABOVE_CEILING', ceilingSubunits: room, ...paymentsView() };
        }
        state.myPayments.push({
          id: nextId('pay'), amountSubunits: amount, hereSubunits: amount,
          app: (body.app as string | null) ?? null, settledAt: Date.now(),
        });
        return { ok: true, reason: null, ceilingSubunits: null, ...paymentsView() };
      }

      case 'payment': {
        const i = state.myPayments.findIndex((p) => p.id === body.settlementId);
        if (i < 0) return { ok: false, reason: 'GONE', ceilingSubunits: null, ...paymentsView() };
        const amount = Number(body.amountSubunits);
        const room = state.myPayments[i].hereSubunits + paymentsView().remainingSubunits;
        if (amount < 0 || amount > room) {
          return { ok: false, reason: 'ABOVE_CEILING', ceilingSubunits: room, ...paymentsView() };
        }
        if (amount === 0) state.myPayments.splice(i, 1);
        else state.myPayments[i] = { ...state.myPayments[i], id: nextId('pay'), amountSubunits: amount, hereSubunits: amount };
        return { ok: true, reason: null, ceilingSubunits: null, ...paymentsView() };
      }

      case 'done':
        state.doneAt = body.done ? Date.now() : null;
        return { ok: true };


      case 'group-view':
        // Like the server, the group needs a session it still knows: an unknown visitor holding an old one
        // is refused, and the invite page falls back to "Who are you?".
        if (!state.me || !body.sessionToken) fail('SESSION_REQUIRED', 401);
        return groupView(state.me ?? 'u-purity', body.token === 'mockmockmockmock' && !QUICK);

      case 'group-pay': {
        const me = state.me ?? 'u-purity';
        // "They paid me" (fromUserId) flips who owes whom; the guest is always one side.
        const from = body.fromUserId ? String(body.fromUserId) : me;
        const to = body.fromUserId ? me : String(body.toUserId);
        const openShares = (debtor: string, payer: string) => groupState.expenses
          .filter((e) => e.payerUserId === payer && (!body.expenseId || e.id === body.expenseId))
          .flatMap((e) => e.shares.filter((s) => s.userId === debtor && s.owedSubunits - s.paid > 0))
          .reverse();
        const total = (list: MockShare[]) => list.reduce((t, s) => t + s.owedSubunits - s.paid, 0);
        const cancel = body.net ? total(openShares(to, from)) : 0;
        const cash = Number(body.amountSubunits);
        const ceiling = Math.max(total(openShares(from, to)) - cancel, 0);
        if (!(cash > 0) || cash > ceiling) return { ok: false, reason: 'ABOVE_CEILING', ceilingSubunits: ceiling };
        const id = `gp-${Date.now()}`;
        const record = (rowId: string, debtor: string, payer: string, amount: number) => {
          const applied: Array<{ expenseId: string; subunits: number }> = [];
          let left = amount;
          for (const s of openShares(debtor, payer)) {
            const apply = Math.min(left, s.owedSubunits - s.paid);
            s.paid += apply;
            left -= apply;
            const e = groupState.expenses.find((x) => x.shares.includes(s))!;
            if (apply > 0) applied.push({ expenseId: e.id, subunits: apply });
          }
          groupState.payments.push({
            id: rowId, fromUserId: debtor, toUserId: payer, amountSubunits: amount, currency: 'USD', settledAt: Date.now(),
            paymentApp: null, createdBy: me, chainId: rowId, linkId: cancel > 0 ? id : undefined, applied, proof: null,
          });
        };
        record(id, from, to, cash + cancel);
        if (cancel > 0) record(`${id}-back`, to, from, cancel);
        return { ok: true, reason: null, settlementId: id };
      }

      case 'group-comment': {
        const list = (groupState.comments[String(body.expenseId)] ??= []);
        const id = `cm-${Date.now()}`;
        list.push({ id, userId: state.me ?? 'u-purity', body: String(body.body), createdAt: Date.now() });
        return { ok: true, commentId: id };
      }

      case 'group-payment-proof': {
        const p = groupState.payments.find((x) => x.id === body.settlementId);
        if (!p) fail('NOT_FOUND', 404);
        const file = body.file as { data: string; mimeType: string } | null;
        p!.proof = file ? { id: `pf-${Date.now()}`, url: `data:${file.mimeType};base64,${file.data}`, uploadedBy: state.me ?? 'u-purity' } : null;
        return { ok: true, proof: p!.proof };
      }

      case 'group-receipt-scan':
        // A fixed read, so the scan button can be walked through without a paid model call.
        return body.mode === 'summary'
          ? { configured: true, summary: { merchant_name: 'Lula Cafe', short_title: 'Lula Cafe', total_subunits: 6420, currency: 'USD' } }
          : {
              configured: true,
              verified: true,
              receipt: {
                currency: 'USD', merchant_name: 'Lula Cafe', tax_subunits: 412, gratuity_subunits: 0, tip_subunits: 900,
                discount_subunits: 0, other_charges_subunits: 0,
                items: [
                  { label: 'Pasta', quantity: 1, line_total_subunits: 2200 },
                  { label: 'Burger', quantity: 1, line_total_subunits: 1800 },
                  { label: 'Iced tea', quantity: 2, line_total_subunits: 1108 },
                ],
              },
            };

      case 'group-expense-create': {
        const me = state.me ?? 'u-purity';
        const people = peopleIds(body.people as never);
        const items = (body.items as Array<{ lineTotalSubunits: number }> | undefined) ?? [];
        const x = body.extras as { tax: number; tip: number; gratuity: number; discount: number; other: number } | undefined;
        const extra = x ? x.tax + x.tip + x.gratuity + x.other - x.discount : 0;
        const amount = body.splitMode === 'ITEMIZED' ? items.reduce((t, i) => t + i.lineTotalSubunits, 0) + extra : Number(body.amountSubunits);
        const id = `gx-${Date.now()}`;
        groupState.expenses.unshift({
          id, title: String(body.title), date: String(body.date), createdAt: Date.now(), amountSubunits: amount, currency: 'USD',
          payerUserId: String(body.payerUserId), splitMode: String(body.splitMode), splitVersion: 1, createdBy: me,
          categoryId: (body.categoryId as string | null | undefined) ?? null,
          shares: body.splitMode === 'ITEMIZED' ? [] : sharesFor(String(body.splitMode), amount, people),
          participantIds: body.splitMode === 'ITEMIZED' ? people.map((p) => p.id) : [], lineCount: items.length,
        });
        return { ok: true, reason: null, expenseId: id, billToken: body.splitMode === 'ITEMIZED' ? 'mockmockmockmock' : null };
      }

      case 'group-expense-edit': {
        const e = groupState.expenses.find((x) => x.id === body.expenseId);
        if (!e) return { ok: false, reason: 'GONE' };
        const money = body.amountSubunits !== undefined || body.people !== undefined;
        const extras = body.taxSubunits !== undefined || body.tipSubunits !== undefined;
        if ((money || extras) && body.baseSplitVersion !== e.splitVersion) return { ok: false, reason: 'STALE' };
        if (body.payerUserId && body.payerUserId !== e.payerUserId) {
          const paid = groupState.payments.filter((p) => p.applied.some((a) => a.expenseId === e.id));
          const agreed = (body.voidPaymentIds as string[] | undefined) ?? [];
          if (paid.some((p) => !agreed.includes(p.id))) {
            return { ok: false, reason: 'PAYMENTS', payments: paid.map((p) => ({
              ids: [p.id], fromUserId: p.fromUserId, toUserId: p.toUserId, amountSubunits: p.amountSubunits, currency: p.currency,
              app: p.paymentApp, settledAt: p.settledAt,
              alsoFor: p.applied.filter((a) => a.expenseId !== e.id).map((a) => groupState.expenses.find((x) => x.id === a.expenseId)?.title ?? ''),
            })) };
          }
          groupState.payments = groupState.payments.filter((p) => !paid.includes(p));
        }
        const before = snapshotOf(e);
        const snapshot = structuredClone(e);
        if (body.title) e.title = String(body.title);
        if (body.date) e.date = String(body.date);
        if (body.categoryId) e.categoryId = String(body.categoryId);
        if (e.splitMode === 'ITEMIZED') {
          if (body.payerUserId) e.payerUserId = String(body.payerUserId);
          if (extras) {
            const was = (e.taxSubunits ?? 0) + (e.tipSubunits ?? 0);
            e.taxSubunits = Number(body.taxSubunits ?? e.taxSubunits ?? 0);
            e.tipSubunits = Number(body.tipSubunits ?? e.tipSubunits ?? 0);
            e.amountSubunits += e.taxSubunits + e.tipSubunits - was;
            e.splitVersion += 1;
          }
        }
        if (money) {
          e.amountSubunits = Number(body.amountSubunits ?? e.amountSubunits);
          e.payerUserId = String(body.payerUserId ?? e.payerUserId);
          e.splitMode = String(body.splitMode ?? e.splitMode);
          e.shares = sharesFor(e.splitMode, e.amountSubunits, peopleIds(body.people as never));
          e.splitVersion += 1;
        }
        const editId = `ge-${Date.now()}`;
        groupState.edits.unshift({ id: editId, expenseId: e.id, actorUserId: state.me ?? 'u-purity', before, after: snapshotOf(e), createdAt: Date.now(), undone: false, snapshot });
        return { ok: true, reason: null, changed: true, editId };
      }

      case 'group-member-add': {
        const name = String(body.name ?? '').trim().replace(/\s+/g, ' ');
        const clash = Object.entries(NAMES).find(([, n]) => n.toLowerCase() === name.toLowerCase());
        if (clash) return { ok: false, reason: 'NAME_TAKEN', name: clash[1], userId: clash[0] };
        const id = `u-${name.toLowerCase().replace(/\W+/g, '-')}`;
        NAMES[id] = name;
        return { ok: true, userId: id, name };
      }

      case 'group-expense-undo': {
        const edit = groupState.edits.find((x) => x.id === body.editId);
        if (!edit || edit.undone) return { ok: true, changed: false, reason: null };
        const i = groupState.expenses.findIndex((x) => x.id === edit.expenseId);
        groupState.expenses[i] = { ...edit.snapshot, splitVersion: groupState.expenses[i].splitVersion + 1 };
        edit.undone = true;
        return { ok: true, changed: true, reason: null };
      }

      case 'release':
        state.me = null;
        return { ok: true, released: true };

      default:
        fail('NOT_FOUND', 404);
    }
  }
}
