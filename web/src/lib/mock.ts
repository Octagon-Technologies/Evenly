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
 *   `?mock&as=purity`     → a recognised returning guest               → frame 3
 *   `?mock&state=expired` → legacy expiry or temporary refusal          → frame 9
 *   `?mock&state=gone`    → revoked / deleted
 *   `?mock&race=payer`    → every "I paid" loses the causal race (spec E25)
 *
 * The group invite page takes the same fixture: `/j/01a16973-8c78-7001-9dd8-3bdbc21b7339?mock`
 * (add `&as=new` for an empty list, `&as=purity` for a returning guest, then Back for "Your groups";
 * `&home=many` puts a bill, a one-time split and a revoked link on it too). Typing "Mary" hits the
 * exact-duplicate block; "Purityy" gets the "did you mean her?" suggestion. After picking a name the page
 * becomes the group page (docs/features/web-group-page.md), served by the `group-*` cases below.
 */

import { ApiError, setTransport, type ApiErrorCode } from './api.ts';
import { splitBill, toSplitInput } from './money/index.ts';
import type { BillResponse } from './api.ts';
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
  items: [...ITEMS],
  /** The bill's change log. Named for the wire field, which is named for the table. */
  pendingEdits: [] as Array<Record<string, unknown>>,
  /** The causal Zone-2 version a payer write is decided against (spec §5.5, E25). */
  splitVersion: 1,
  participants: ['u-andrew', 'u-mary', 'u-bob', 'u-steve', 'u-mo'],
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
    title: 'Tuk Tuk Kitchen',
    currency: 'USD',
    totalSubunits: ITEMS.reduce((s, i) => s + i.line_total_subunits, 0) + 1340 + 2800,
    itemCount: ITEMS.length,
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

const groupState = {
  expenses: [
    { id: 'gx-ramen', title: 'Ramen night', date: '2026-11-23', createdAt: 5, amountSubunits: 9640, currency: 'USD',
      payerUserId: 'u-andrew', splitMode: 'ITEMIZED', splitVersion: 1, createdBy: 'u-andrew', shares: [],
      participantIds: ['u-andrew', 'u-mary', 'u-purity', 'u-mo', 'u-kim'], lineCount: 6, taxSubunits: 780, tipSubunits: 1200 },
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

function snapshotOf(e: MockExpense) {
  return {
    title: e.title, amount: e.amountSubunits, payer: e.payerUserId, split_mode: e.splitMode,
    date: e.date, category: e.categoryId ?? null, tax: e.taxSubunits ?? 0, tip: e.tipSubunits ?? 0,
    shares: e.shares.map((s) => ({ id: s.id, user_id: s.userId, owed: s.owedSubunits, exact: s.exactSubunits })),
  };
}

function groupView(me: string, billOnly = false) {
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
      payerOutsideName: null, categoryId: null, ...e, iClaimed: false, iAmDone: false,
      receipts: groupState.receipts[e.id] ?? [], comments: groupState.comments[e.id] ?? [],
      shares: e.shares.map((s) => ({ userId: s.userId, owedSubunits: s.owedSubunits, exactSubunits: s.exactSubunits, percent: s.percent ?? null,
        remainingSubunits: s.userId === e.payerUserId ? 0 : s.owedSubunits - s.paid })),
    })),
    payments: [...groupState.payments].sort((a, b) => b.settledAt - a.settledAt),
    edits: groupState.edits.map(({ snapshot: _s, ...rest }) => rest),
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
  if (as === 'purity') {
    // A returning guest on the invite page has this browser's session stored, as after a real join.
    const invite = location.pathname.match(/^\/j\/([^/]+)/)?.[1];
    if (invite) saveInviteSession(invite, 'Tulum trip', 'mock-session');
    // And on a bill link, so "Viewing as" and Back can let go of the name as they do for a real guest.
    const bill = new URLSearchParams(location.search).get('b');
    if (bill) saveSessionToken(bill, 'Tuk Tuk Kitchen', 'mock-session');
    state.me = 'u-purity';
    ensureParticipant('u-purity');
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
    if (!READS.has(action)) version++;
    if (['payments', 'pay-once', 'payment'].includes(action) && state.me) {
      const bill = await route('bill', body) as BillResponse;
      state.myOwedSubunits = bill.fixedShares?.find((s) => s.userId === state.me)?.owedSubunits
        ?? splitBill(toSplitInput(bill)).owedByUser[state.me] ?? 0;
    }
    const res = await route(action, body);
    if ((action === 'bill' || action === 'group-view') && res && typeof res === 'object') return { ...res, version };
    if (action === 'servings') return { ok: true, bill: { ...((await route('bill', body)) as object), version } };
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
        if (state.me) {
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
        if (QUICK) {
          const uber = groupState.expenses.find((e) => e.id === 'gx-uber')!;
          return {
            expense: { id: 'gx-uber', title: 'Airport Uber', currency: 'USD', taxSubunits: 0, gratuitySubunits: 0, tipSubunits: 0,
              tipSplitMode: 'EVEN', discountSubunits: 0, splitVersion: uber.splitVersion },
            items: [], claims: [], shares: [], pendingEdits: [],
            fixedShares: uber.shares.map((sh) => ({ userId: sh.userId, owedSubunits: sh.owedSubunits })),
            participants: uber.shares.map((sh) => ({ userId: sh.userId, name: NAMES[sh.userId] ?? 'Someone', doneAt: null })),
            namesByUser: NAMES,
            payer: { userId: 'u-andrew', name: NAMES['u-andrew'], app: null, handle: null },
          };
        }
        return {
          expense: {
            id: 'e-ramen',
            title: 'Tuk Tuk Kitchen',
            currency: 'USD',
            taxSubunits: 1340,
            gratuitySubunits: 0,
            tipSubunits: 2800,
            tipSplitMode: 'EVEN',
            discountSubunits: 0,
            splitVersion: state.splitVersion,
          },
          items: state.items,
          claims: state.claims,
          shares: state.shares,
          pendingEdits: state.pendingEdits,
          participants: state.participants.map((userId) => ({
            userId,
            name: NAMES[userId] ?? 'Someone',
            doneAt: userId === state.me ? state.doneAt : null,
          })),
          namesByUser: NAMES,
          payer: {
            userId: state.payerUserId,
            name: NAMES[state.payerUserId] ?? null,
            app: state.payerUserId === 'u-andrew' ? 'venmo' : null,
            handle: state.payerUserId === 'u-andrew' ? '@andrew-chelimo' : null,
          },
        };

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

      case 'servings': {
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

      case 'add-once':
      case 'edit': {
        // Applies, in one step, exactly like `apply_web_bill_edit` does server-side. previous_* are
        // captured here from the row as it stands, because they are what Undo restores.
        const id = nextId('pe');
        const kind = String(body.kind);
        const target = state.items.find((i) => i.id === body.itemId);
        const previous = target
          ? {
              previous_label: target.label,
              previous_quantity: target.quantity,
              previous_unit_price_subunits: Math.round(target.line_total_subunits / Math.max(target.quantity, 1)),
              previous_line_total_subunits: target.line_total_subunits,
            }
          : { previous_label: null, previous_quantity: null, previous_unit_price_subunits: null, previous_line_total_subunits: null };
        let itemId = (body.itemId as string | null) ?? null;

        if (kind === 'ADD') {
          const quantity = Math.max(Number(body.quantity ?? 1), 1);
          itemId = nextId('i');
          state.claims.push({ id: nextId('c'), item_id: itemId, user_id: state.me!, quantity });
          state.items = [
            ...state.items,
            {
              id: itemId,
              label: String(body.label ?? 'Item'),
              quantity,
              line_total_subunits: Number(body.unitPriceSubunits ?? 0) * quantity,
              sort_order: state.items.length + 1,
            },
          ];
        } else if (target) {
          state.items = state.items.map((i) => {
            if (i.id !== target.id) return i;
            if (kind === 'RELABEL') return { ...i, label: String(body.label ?? i.label) };
            if (kind === 'REPRICE') {
              return { ...i, line_total_subunits: Number(body.unitPriceSubunits ?? 0) * i.quantity };
            }
            const quantity = Math.max(Number(body.quantity ?? i.quantity), 1);
            const perUnit = Number(body.unitPriceSubunits ?? Math.round(i.line_total_subunits / Math.max(i.quantity, 1)));
            return { ...i, quantity, line_total_subunits: perUnit * quantity };
          });
          if (kind === 'REMOVE') {
            state.items = state.items.filter((i) => i.id !== target.id);
            state.claims = state.claims.filter((c) => c.item_id !== target.id);
            state.shares = state.shares.filter((sh) => sh.item_id !== target.id);
          }
        }

        state.splitVersion += 1;
        state.pendingEdits.push({
          id,
          item_id: itemId,
          kind,
          proposed_label: body.label ?? null,
          proposed_quantity: body.quantity ?? null,
          proposed_unit_price_subunits: body.unitPriceSubunits ?? null,
          ...previous,
          proposed_by: state.me,
          proposed_at: Date.now(),
          decided_at: Date.now(),
          decided_by: state.me,
          decision: 'APPLIED',
        });
        return { ok: true, editId: id, itemId };
      }

      case 'undo': {
        // First-undo-wins, and a second undo is a no-op rather than an error.
        const change = state.pendingEdits.find((e) => e.id === body.editId);
        if (!change || change.decision !== 'APPLIED') return { ok: true, changed: false };
        const itemId = change.item_id as string;
        if (change.kind === 'ADD') {
          state.items = state.items.filter((i) => i.id !== itemId);
          state.claims = state.claims.filter((c) => c.item_id !== itemId);
          state.shares = state.shares.filter((sh) => sh.item_id !== itemId);
        } else if (change.kind === 'REMOVE') {
          state.items = [
            ...state.items,
            {
              id: itemId,
              label: String(change.previous_label ?? 'Item'),
              quantity: Number(change.previous_quantity ?? 1),
              line_total_subunits: Number(change.previous_line_total_subunits ?? 0),
              sort_order: state.items.length + 1,
            },
          ];
        } else {
          state.items = state.items.map((i) =>
            i.id === itemId
              ? {
                  ...i,
                  label: String(change.previous_label ?? i.label),
                  quantity: Number(change.previous_quantity ?? i.quantity),
                  // The stored line total, never per-unit x quantity: rebuilding a $10.00 line over 3
                  // units from the rounded per-unit gives back $9.99.
                  line_total_subunits: Number(change.previous_line_total_subunits ?? i.line_total_subunits),
                }
              : i,
          );
        }
        state.splitVersion += 1;
        change.decision = 'UNDONE';
        change.decided_at = Date.now();
        change.decided_by = state.me;
        return { ok: true, changed: true };
      }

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
