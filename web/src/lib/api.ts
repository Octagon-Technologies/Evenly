/**
 * The only way this bundle talks to a server.
 *
 * Every guest read and write goes through the `web-claim` edge function, which holds the service key
 * and does its own authorisation per endpoint (spec §4.1). **This bundle ships no Supabase client and
 * no anon key.** If you are about to add one, stop: a browser talking to PostgREST directly turns this
 * feature into a data breach.
 *
 * `verify_jwt = false` for that function (it authenticates the bill token itself), so no `apikey` or
 * `Authorization` header is sent from here — there is no key to send.
 */

import { capitalizeNamesIn, LEDGER_SCALE } from './format.ts';
import type { BillPayload } from './money/fromApi.ts';

const BASE: string = (import.meta.env.VITE_WEB_CLAIM_URL as string | undefined)?.replace(/\/+$/, '') ?? '';

/**
 * Runs `web-claim` next to the database (ShareCost is us-east-1), not next to the guest. Left to itself
 * Supabase runs the function in the region nearest the caller, and every one of an action's serial
 * queries then crosses an ocean: on 2026-12-18 `group-view` took a p50 of 2.7s from ap-south-1 against
 * 0.9s nearer the database, and opening a group link took about 6s. One hop from the guest to Virginia
 * is far cheaper than ten hops from Mumbai to it.
 *
 * A query parameter, never the `x-region` header: a custom header brings back the CORS preflight that
 * `text/plain` exists to avoid (see the transport below). Move this if the database ever moves.
 */
const FUNCTION_REGION = 'us-east-1';

/** Error codes the edge function returns. `NETWORK` is ours, for a request that never landed. */
export type ApiErrorCode =
  | 'GONE'
  | 'EXPIRED'
  | 'OVERCLAIMED'
  | 'BAD_REQUEST'
  | 'BACKEND'
  | 'NOT_FOUND'
  | 'METHOD_NOT_ALLOWED'
  | 'SESSION_REQUIRED'
  | 'CLAIMED_ELSEWHERE'
  | 'NETWORK'
  | 'CHANGED_SINCE';

export class ApiError extends Error {
  code: ApiErrorCode;
  status: number;
  detail?: string;

  constructor(code: ApiErrorCode, status: number, detail?: string) {
    super(detail ? `${code}: ${detail}` : code);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.detail = detail;
  }

  /** The link is dead or the bill is gone — the page becomes read-only, not an error toast. */
  get isTerminal(): boolean {
    return this.code === 'GONE' || this.code === 'EXPIRED';
  }
}

/** One payment the guest recorded. `hereSubunits` is what it put on this bill. */
export interface MyPayment {
  id: string;
  amountSubunits: number;
  hereSubunits: number;
  app: string | null;
  settledAt: number;
  /** Part of a netted payment over several bills: it can be removed whole, but not changed here. */
  linked?: boolean;
}

export interface MyPayments {
  owedSubunits: number;
  remainingSubunits: number;
  /** What money the guest paid ahead put on this bill. Absent from a server older than 2026-12-15. */
  coveredSubunits?: number;
  payments: MyPayment[];
}

export interface PaymentWriteResult extends MyPayments {
  ok: boolean;
  reason: 'ABOVE_CEILING' | 'NOT_OWED' | 'NOT_COVERED' | 'GONE' | 'LINKED' | null;
  ceilingSubunits: number | null;
}

export interface BillHeader {
  /** 'quick' for a quick split (a hidden one-bill group): name the payer, never the group. */
  kind?: 'group' | 'quick';
  /** Set for a quick split only. */
  payerName?: string | null;
  /** A group bill's group invite token: once the guest has a name, the page opens `/j/<token>`. Null for a
   *  quick split, and absent from a function deployed before it. */
  groupToken?: string | null;
  groupName: string;
  title: string;
  currency: string;
  totalSubunits: number;
  itemCount: number;
  claimedCount: number;
  participantCount: number;
}

export interface Evidence {
  title: string;
  date: string;
  amountSubunits: number;
  /** The expense's own currency. The bill flow formats with the bill's; the invite page has no bill. */
  currency?: string;
}

export interface Candidate {
  userId: string;
  name: string;
  evidence: Evidence[];
}

export type ResolveResponse =
  | { state: 'welcome_back'; header: BillHeader; identity: { userId: string; name: string } }
  | { state: 'pick_name'; header: BillHeader; candidates: Candidate[] }
  | { state: 'name_entry'; header: BillHeader }
  | { state: 'claimed_elsewhere'; header: BillHeader };

/** Three possible outcomes, never two at once: blocked (exact dupe), suggested (fuzzy), or created. */
export type NameResponse =
  | { blocked: true; suggestions: string[] }
  | { suggestion: Candidate }
  | { created: true; userId: string; sessionToken: string; header: BillHeader };

export type ClaimPlaceholderResponse =
  | { won: false; winnerSessionId: string | null }
  | { won: true; sessionToken: string; userId: string; name: string; header: BillHeader };

export interface BillResponse extends BillPayload {
  /** When the group last changed, as `version` returns it; the page re-reads only when that moves. */
  version?: number;
  /** Each person's decided share on an even or by-amount bill; empty on an itemized one. */
  fixedShares?: Array<{ userId: string; owedSubunits: number }>;
  /** `splitVersion` is the causal base a payer write is decided against (spec §5.5, E25). */
  expense: BillPayload['expense'] & { title: string; currency: string; splitVersion: number; date?: string | null; categoryId?: string | null; amountSubunits?: number };
  items: Array<{
    id: string;
    label: string;
    quantity: number;
    line_total_subunits: number;
    sort_order: number | null;
  }>;
  claims: Array<{ id: string; item_id: string; user_id: string; quantity: number }>;
  shares: Array<{
    id: string;
    item_id: string;
    user_id: string;
    portion_id: string | null;
    quantity: number;
    added_by: string | null;
  }>;
  /** Named `pendingEdits` on the wire because the table is still `pending_item_edits`; nothing about it
   *  is pending. Renaming a synced column costs more than the confusion it removes. */
  pendingEdits: BillChange[];
  webExpenseEdits?: GroupEdit[];
  expenseHistory?: AppBillEdit[];
  groupMembers?: Array<{ userId: string; name: string }>;
  participants: Array<{ userId: string; name: string; doneAt: number | null }>;
  namesByUser: Record<string, string>;
  payer: { userId: string | null; name: string | null; app: string | null; handle: string | null };
}

export type EditKind = 'ADD' | 'RELABEL' | 'REPRICE' | 'REQUANTITY' | 'REMOVE';

/**
 * One entry in the bill's change log (spec §2.7, §5.2).
 *
 * **Every row here has already moved the money.** An edit applies on write, so `items`/`claims` in the
 * same response already reflect it and this must never be folded into the split a second time. The row
 * exists so the change can be shown and undone, not so a total can be guessed at.
 *
 * `APPLIED` is live and undoable; `UNDONE` is history. `item_id` is always set, including on an `ADD`,
 * where it is the line that ADD created.
 */
export interface BillChange {
  id: string;
  item_id: string | null;
  kind: EditKind;
  proposed_label: string | null;
  proposed_quantity: number | null;
  proposed_unit_price_subunits: number | null;
  previous_label: string | null;
  previous_quantity: number | null;
  previous_unit_price_subunits: number | null;
  proposed_by: string;
  proposed_at: number;
  decided_at: number | null;
  decided_by: string | null;
  decision: 'APPLIED' | 'UNDONE' | null;
  changedSince?: boolean;
  canUndo?: boolean;
  previous_line_total_subunits?: number | null;
  proposed_line_total_subunits?: number | null;
  request_id?: string | null;
}

export interface BillDetailsFields {
  title: string;
  date: string;
  categoryId: string | null;
  payerId: string | null;
}
export interface BillChargeFields {
  tax: number;
  gratuity: number;
  other: number;
  tip: number;
  discount: number;
}
export interface BillLineFields {
  label: string;
  quantity: number;
  lineTotalSubunits: number;
}
/** A payment that has to go before a bill's payer can change. Send its [ids] back as `voidPaymentIds` to agree. */
export interface BlockingPayment {
  ids: string[];
  fromUserId: string;
  toUserId: string;
  amountSubunits: number;
  currency: string;
  app: string | null;
  settledAt: number;
  /** Other bills it paid toward, which become unpaid again. */
  alsoFor: string[];
}
export type FieldEdits<T> = { [K in keyof T]?: { base: T[K]; value: T[K] } };
export interface BillLineEdit {
  op: 'add' | 'edit' | 'remove';
  itemId?: string;
  label?: string;
  quantity?: number;
  unitSubunits?: number;
  lineTotalSubunits?: number;
  base?: Partial<BillLineFields>;
}
export interface BillEditRequest {
  baseSplitVersion: number;
  details?: FieldEdits<BillDetailsFields> & { payerId?: { voidPaymentIds?: string[] } };
  charges?: FieldEdits<BillChargeFields>;
  lines: BillLineEdit[];
}
export interface BillEditCurrent {
  details: BillDetailsFields;
  charges: BillChargeFields;
  lines: Array<BillLineFields & { itemId: string }>;
  splitVersion: number;
  actorName?: string | null;
}
export type BillEditRefusal = 'INVALID' | 'NOT_A_MEMBER' | 'UNSUPPORTED' | 'REQUEST_REUSED';
export type BillEditResult =
  | { ok: true; changed: boolean; splitVersion: number; editIds: string[]; expenseEditIds: string[]; addedItemIds: string[]; bill: BillResponse }
  | { ok: false; reason: 'STALE'; conflicts: string[]; current: BillEditCurrent; detail?: string | null; bill: BillResponse }
  | { ok: false; reason: 'PAYMENTS'; payments: BlockingPayment[]; detail?: string | null; bill: BillResponse }
  | { ok: false; reason: BillEditRefusal; detail: string | null; conflicts?: string[]; current?: null; bill: BillResponse };
export type AddLineResult =
  | { ok: true; itemId: string; editId: string; bill: BillResponse }
  | { ok: false; reason: BillEditRefusal; detail: string | null; bill: BillResponse };
export interface AppBillEdit {
  id: string;
  actorUserId: string;
  createdAt: number;
  kind: string;
  /** Explicitly identified app-only events; web audit mirrors are omitted by the server. */
  fields?: string[];
  itemIds?: string[];
}
export interface BillScope { expenseId: string; sessionToken: string }

/** Swapped for the dev fixture by `main.ts` when the page is opened with `?mock`. */
export type Transport = (action: string, body: Record<string, unknown>) => Promise<unknown>;

let transport: Transport = async (action, body) => {
  let res: Response;
  try {
    res = await fetch(`${BASE}/${action}?forceFunctionRegion=${FUNCTION_REGION}`, {
      method: 'POST',
      // text/plain, not application/json: it makes this a CORS "simple request", so the browser sends
      // it straight away instead of first asking the server's permission with an OPTIONS round trip.
      // The body is still JSON and the function reads it as JSON whatever this header says.
      headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
      body: JSON.stringify({ ...body, ledgerScale: LEDGER_SCALE }),
    });
  } catch {
    // A write that never landed is reported, never treated as saved.
    throw new ApiError('NETWORK', 0, 'no connection');
  }
  const payload = (await res.json().catch(() => ({}))) as { error?: string; reason?: string; detail?: string };
  if (!res.ok) {
    throw new ApiError(((payload.error ?? payload.reason) as ApiErrorCode) ?? 'BACKEND', res.status, payload.detail);
  }
  return payload;
};

export function setTransport(next: Transport): void {
  transport = next;
}

function post<T>(action: string, body: Record<string, unknown>): Promise<T> {
  // Names are capitalized once, here, as the app does in its name maps (web/AGENTS.md: copy the app).
  return transport(action, body).then((res) => capitalizeNamesIn(res)) as Promise<T>;
}

/**
 * The group name behind a `/j/:token` invite link, or `null` for every other outcome (unknown token,
 * deleted group, rate limit, backend error, no connection). The server answers all of those with the
 * same 200, and so does this: the page falls back to generic copy and has nothing to branch on.
 */
export async function invitePreview(token: string): Promise<string | null> {
  try {
    const res = await post<{ groupName?: string | null }>('invite-preview', { token });
    return typeof res.groupName === 'string' && res.groupName.trim() ? res.groupName : null;
  } catch {
    return null;
  }
}

/** What the `/j/` invite page shows before asking for anything: proof the group is real. */
export interface InviteHeader {
  groupName: string;
  emoji: string;
  memberCount: number;
  /** First names of the earliest members, at most four. */
  memberNames: string[];
}

export type InviteResolveResponse =
  | { state: 'welcome_back'; header: InviteHeader; identity: { userId: string; name: string } }
  | { state: 'pick_name'; header: InviteHeader; candidates: Candidate[] }
  | { state: 'name_entry'; header: InviteHeader }
  | { state: 'claimed_elsewhere'; header: InviteHeader };

export type InviteNameResponse =
  | { blocked: true; suggestions: string[] }
  | { suggestion: Candidate }
  | { created: true; userId: string; name: string; sessionToken: string };

export type InviteClaimResponse =
  | { won: false }
  | { won: true; sessionToken: string; userId: string; name: string };

/** Joining a group from its invite link, no app (`marketing/Join.svelte`). Same identity model as a bill. */
export const inviteApi = {
  resolve: (token: string, sessionToken: string | null) =>
    post<InviteResolveResponse>('invite-resolve', { token, sessionToken }),
  name: (token: string, name: string, force = false) =>
    post<InviteNameResponse>('invite-name', { token, name, force }),
  claim: (token: string, placeholderUserId: string) =>
    post<InviteClaimResponse>('invite-claim', { token, placeholderUserId }),
};

/** One currency's total, as the home page shows it. */
export interface HomeAmount {
  currency: string;
  subunits: number;
}

/** One row of the web home page (`web-claim` `home`). */
export type HomeEntry =
  | {
      token: string;
      ok: true;
      groupId: string;
      /** `bill` for a bill link: confined to that one bill, so it is shown as the bill, not the group. */
      kind: 'group' | 'bill';
      quick: boolean;
      groupName: string;
      emoji: string;
      memberCount: number;
      /** So a group with nothing in it yet is not called settled. */
      expenseCount: number;
      billTitle: string | null;
      payerName: string | null;
      iOwe: HomeAmount[];
      owedToMe: HomeAmount[];
      version: number;
    }
  | { token: string; ok: false; reason: 'gone' | 'session' | 'error' };

export const homeApi = {
  /** Every link this browser holds a session on, read in one call. A bad link fails alone, never the call. */
  read: (entries: Array<{ token: string; sessionToken: string }>) =>
    post<{ entries: HomeEntry[] }>('home', { entries }),
};

export const api = {
  /** Landing branch (spec §3.1). */
  resolve: (token: string, sessionToken: string | null) =>
    post<ResolveResponse>('resolve', { token, sessionToken }),

  /** Submit a typed name. `force` accepts a fuzzy suggestion's rejection and creates anyway (§3.2). */
  name: (token: string, name: string, force = false) => post<NameResponse>('name', { token, name, force }),

  /** "That's me" on the evidence list. First claim wins (§5.4). */
  claimPlaceholder: (token: string, placeholderUserId: string) =>
    post<ClaimPlaceholderResponse>('claim-placeholder', { token, placeholderUserId }),

  /** The claim list's raw rows. Money is computed here in the browser, never returned by the server. */
  bill: (token: string, scope?: BillScope) => post<BillResponse>('bill', { token, ...scope }),

  /** When the bill's group last changed (epoch ms). Takes a bill or invite token. */
  version: (token: string) => post<{ version: number }>('version', { token }),

  /** Solo claim / unclaim. `quantity: 0` removes. */
  claim: (token: string, sessionToken: string, itemId: string, quantity: number) =>
    post<{ ok: true }>('claim', { token, sessionToken, itemId, quantity }),

  /** Join a line someone else already claimed — the one write a guest cannot make directly (§5.3). */
  join: (token: string, sessionToken: string, itemId: string, portionId?: string | null, overClaimAck = false) =>
    post<{ ok: true; portionId: string; quantity: number; members: string[] }>('join', {
      token,
      sessionToken,
      itemId,
      portionId: portionId ?? null,
      overClaimAck,
    }),

  /** Declare who had a line together — the share sheet (§3.4). Caller is always included. */
  share: (token: string, sessionToken: string, itemId: string, memberUserIds: string[], overClaimAck = false) =>
    post<{ ok: true; portionId: string; members: string[] }>('share', {
      token,
      sessionToken,
      itemId,
      memberUserIds,
      overClaimAck,
    }),

  addBillPerson: (token: string, sessionToken: string, person: { userId: string } | { name: string }, expenseId?: string) =>
    post<{ ok: true; userId: string; bill: BillResponse } |
      { ok: false; reason: 'NAME_TAKEN' | 'NOT_IN_GROUP' | 'TOO_MANY_NAMES'; name?: string; userId?: string }>(
      'bill-person-add', { token, sessionToken, expenseId, ...person }),

  /** Who had each serving of a line (the app's servings sheet). Rebuilds the whole line; anyone on the bill. */
  servings: (token: string, sessionToken: string, itemId: string, servings: string[][], expected?: { quantity: number; slots: string[][] }, undo = false, expenseId?: string) =>
    post<{ ok: boolean; bill?: BillResponse; stale?: boolean; reason?: string }>('servings', { token, sessionToken, itemId, servings, expected, undo, expenseId }),

  /** Take myself off a line — the mirror of `join`, writing only my own rows (§2.7, E12). */
  leave: (token: string, sessionToken: string, itemId: string) =>
    post<{ ok: true }>('leave', { token, sessionToken, itemId }),

  /** Change a line. **Applies immediately**, attributed, and announced to the payer (§2.7, §3.6). */
  edit: (
    token: string,
    sessionToken: string,
    edit: { requestId?: string; kind: EditKind; itemId?: string; label?: string; quantity?: number; unitPriceSubunits?: number; expected?: { quantity: number; slots: string[][] } },
    expenseId?: string,
  ) => post<{ ok: boolean; editId: string; itemId: string; stale?: boolean }>(edit.kind === 'ADD' ? 'add-once' : 'edit', { token, sessionToken, ...edit, expenseId }),

  /** Take a change back. Anyone on the bill may (§2.7); undoing twice is a no-op, not an error. */
  undo: (token: string, sessionToken: string, editId: string, expected?: { quantity: number; slots: string[][] }, expenseId?: string) =>
    post<{ ok: boolean; changed: boolean; stale?: boolean; reason?: string; bill?: BillResponse }>('undo', { token, sessionToken, editId, expected, expenseId }),

  editBillOnce: (token: string, sessionToken: string, requestId: string, edit: Omit<BillEditRequest, 'lines'> & { lines?: BillLineEdit[] }, expenseId?: string) =>
    post<BillEditResult>('bill-edit-once', { token, sessionToken, requestId, expenseId, ...edit }),

  addLineOnce: (token: string, sessionToken: string, requestId: string, line: { label: string; quantity: number; unitSubunits?: number; lineTotalSubunits?: number }, expenseId?: string) =>
    post<AddLineResult>('add-line-once', { token, sessionToken, requestId, expenseId, ...line }),

  /** "I paid for this" (§3.8, E24). `baseSplitVersion` is what this page last read; a stale base loses
   *  and comes back with `ok: false` naming whoever the payer now is (E25). Not an error. */
  setPayer: (token: string, sessionToken: string, userId: string, baseSplitVersion: number) =>
    post<{ ok: boolean; stale: boolean; payerUserId: string | null; payerName: string | null; splitVersion: number }>(
      'payer',
      { token, sessionToken, userId, baseSplitVersion },
    ),

  /** What this guest has paid back on this bill, and what is still owed (one-time-splits B4). */
  payments: (token: string, sessionToken: string) => post<MyPayments>('payments', { token, sessionToken }),

  /** "I paid {payer}". Above what is owed comes back `ok: false` with the ceiling, not an error. */
  pay: (token: string, sessionToken: string, amountSubunits: number, app: string | null,
        requestId: string, payerUserId: string, currency: string) =>
    post<PaymentWriteResult>('pay-once', { token, sessionToken, amountSubunits, app, requestId, payerUserId, currency }),

  /** Change your own payment on this bill; 0 removes it. Same `ok: false` + ceiling shape as `pay`. */
  changePayment: (token: string, sessionToken: string, settlementId: string, amountSubunits: number) =>
    post<PaymentWriteResult>('payment', { token, sessionToken, settlementId, amountSubunits }),

  /** A nudge-silencer, not a lock (§3.3, E31). */
  done: (token: string, sessionToken: string, done: boolean) =>
    post<{ ok: true }>('done', { token, sessionToken, done }),

  /** "Not Purity? Use a different name" — releases this browser, never the placeholder (E4, E5). */
  release: (token: string, sessionToken: string) =>
    post<{ ok: true; released: boolean }>('release', { token, sessionToken }),
};

// ── The web group page (`/j/:token` after "who are you?", docs/features/web-group-page.md) ──────────

export interface GroupMember {
  userId: string;
  name: string;
  isPlaceholder: boolean;
}

export interface GroupShare {
  userId: string;
  owedSubunits: number;
  exactSubunits: number | null;
  /** Set on a percentage split: this person's percentage (0 to 100). */
  percent?: number | null;
  /** Owed minus live payments and extra money, 0 on the payer's own share: derived server-side the way the app does. */
  remainingSubunits: number;
  /** What money paid ahead put on this share. Absent from a server older than 2026-12-15. */
  coveredSubunits?: number;
}

/** Paid beyond what was owed and not used by a bill yet: [toUserId] owes it back to [fromUserId]. */
export interface GroupExtra {
  fromUserId: string;
  toUserId: string;
  currency: string;
  leftSubunits: number;
}

export interface GroupExpense {
  id: string;
  title: string;
  date: string;
  createdAt: number;
  amountSubunits: number;
  currency: string;
  payerUserId: string | null;
  payerOutsideName: string | null;
  splitMode: 'EVEN' | 'EXACT' | 'PERCENT' | 'SHARES' | 'ITEMIZED' | string;
  categoryId: string | null;
  splitVersion: number;
  /** Itemized bills' tax and tip; absent from a server older than 2026-12-13. */
  taxSubunits?: number;
  tipSubunits?: number;
  createdBy: string;
  shares: GroupShare[];
  /** Who was there, for an itemized bill. */
  participantIds: string[];
  lineCount: number;
  iClaimed: boolean;
  iAmDone: boolean;
  /** Itemized lines with servings nobody holds yet; absent from a server older than 2026-12-18. */
  openLines?: number;
  /** Receipt photos the app attached. Public URLs, same as the app renders. */
  receipts: Array<{ id: string; url: string | null; mimeType: string }>;
  comments: GroupComment[];
}

export interface GroupComment {
  id: string;
  userId: string;
  body: string;
  createdAt: number;
}

/** A payment's screenshot (docs/features/payment-proof.md). One per payment, kept across edits. */
export interface PaymentProof {
  id: string;
  url: string | null;
  uploadedBy: string;
}

export interface GroupPayment {
  id: string;
  fromUserId: string;
  toUserId: string;
  amountSubunits: number;
  currency: string;
  settledAt: number;
  paymentApp: string | null;
  createdBy: string;
  /** The first payment of its edit chain: what a screenshot hangs off. */
  chainId: string;
  /** Shared by the two rows of one netted payment. */
  linkId?: string | null;
  /** What this payment put on each bill. */
  applied: Array<{ expenseId: string; subunits: number }>;
  proof: PaymentProof | null;
}

export interface ExpenseState {
  title: string;
  amount: number;
  payer: string | null;
  split_mode: string;
  /** Absent on log rows written before 2026-12-13. */
  date?: string;
  category?: string | null;
  tax?: number;
  gratuity?: number;
  other?: number;
  tip?: number;
  discount?: number;
  shares: Array<{ id: string; user_id: string; owed: number; exact: number | null; percent?: number | null }>;
}

export interface GroupEdit {
  id: string;
  expenseId: string;
  actorUserId: string;
  before: ExpenseState;
  after: ExpenseState;
  createdAt: number;
  undone: boolean;
  undoneByUserId?: string | null;
  undoneAt?: number | null;
  requestId?: string | null;
  changedSince?: boolean;
  canUndo?: boolean;
}

export interface GroupView {
  /** When the group last changed, as `version` returns it. */
  version?: number;
  header: { groupName: string; emoji: string; baseCurrency: string };
  me: { userId: string; name: string };
  /** The name was merged into an Evenly account: the group lives in the app now, and this page only reads. */
  readOnly: boolean;
  /** Claim-page tokens for the itemized bills that list the guest. */
  billTokens: Record<string, string>;
  members: GroupMember[];
  expenses: GroupExpense[];
  payments: GroupPayment[];
  /** Absent from a server older than 2026-12-15, and always empty on a bill link. */
  extras?: GroupExtra[];
  edits: GroupEdit[];
}

/** A person in a new or edited split: an existing member, or a name typed in for someone new. */
export interface PersonIn {
  userId?: string;
  newName?: string;
  exactSubunits?: number;
  /** A percentage split: whole numbers that add up to 100. */
  percent?: number;
}

export interface GroupWriteResult {
  ok: boolean;
  reason: 'ABOVE_CEILING' | 'NOT_OWED' | 'STALE' | 'CHANGED_SINCE' | 'UNSUPPORTED' | 'GONE' | 'NAME_TAKEN' | 'INVALID' | 'NOT_A_MEMBER' | 'PAYMENTS' | null;
  /** With `PAYMENTS`: what has to go before the payer can change. Nothing was written. */
  payments?: BlockingPayment[];
  detail?: string;
  ceilingSubunits?: number | null;
  changed?: boolean;
  editId?: string | null;
  expenseId?: string;
  billToken?: string | null;
  settlementId?: string | null;
}

/** An image as `group-payment-proof` takes it: base64 bytes, no data-URL prefix. */
export interface ProofFile {
  data: string;
  mimeType: string;
}

export interface NewExpense {
  requestId?: string;
  title: string;
  amountSubunits: number;
  currency: string;
  date: string;
  payerUserId: string;
  splitMode: 'EVEN' | 'EXACT' | 'PERCENT' | 'ITEMIZED';
  people: PersonIn[];
  categoryId?: string | null;
  items?: Array<{ label: string; quantity: number; lineTotalSubunits: number }>;
  /** Itemized only, from a scanned receipt. */
  extras?: { tax: number; tip: number; gratuity: number; discount: number; other: number };
}

export interface ExpenseEdit {
  expenseId: string;
  baseSplitVersion: number;
  title?: string;
  amountSubunits?: number;
  payerUserId?: string;
  /** The payments the editor agreed to remove so the payer can change. */
  voidPaymentIds?: string[];
  splitMode?: 'EVEN' | 'EXACT' | 'PERCENT';
  people?: PersonIn[];
  date?: string;
  categoryId?: string;
  /** Itemized bills only. */
  taxSubunits?: number;
  tipSubunits?: number;
}

/** `group-member-add`: the members bar's "+ Add". On a clash, `name` and `userId` say who it matched. */
export interface MemberAddResult {
  ok: boolean;
  reason?: 'NAME_TAKEN' | 'INVALID' | null;
  detail?: string;
  name?: string;
  userId?: string;
}

/** One receipt page as the scan sends it: base64 bytes, no data-URL prefix. */
export interface ScanPage {
  data: string;
  mediaType: string;
}

/** "Split one amount" read: enough to fill an even or exact expense. */
export interface ScanSummary {
  merchant_name: string | null;
  short_title: string | null;
  /** 0 when no total could be read. */
  total_subunits: number;
  currency: string | null;
}

/** Itemized read: lines plus the extras that split in proportion, like an app-made bill. */
export interface ScanReceipt {
  currency: string;
  items: Array<{ label: string; quantity: number; line_total_subunits: number }>;
  tax_subunits: number;
  gratuity_subunits: number;
  tip_subunits: number;
  discount_subunits: number;
  other_charges_subunits: number;
  merchant_name: string | null;
}

/** `extract-receipt`'s answer, passed through `web-claim` unchanged. */
export interface ScanResponse {
  configured?: boolean;
  noReceipt?: boolean;
  summary?: ScanSummary;
  receipt?: ScanReceipt;
  verified?: boolean;
}

export const groupApi = {
  /** `mode: 'summary'` reads the total for an even or exact split; no mode reads the lines. */
  scan: (token: string, sessionToken: string, files: ScanPage[], mode: 'summary' | null) =>
    post<ScanResponse>('group-receipt-scan', { token, sessionToken, files, mode }),
  view: (token: string, sessionToken: string) => post<GroupView>('group-view', { token, sessionToken }),
  /** With no `expenseId`, `amountSubunits` is the cash on the pair's difference and the server cancels the
   *  smaller side. Exactly one of `to` ("I paid them") or `from` ("they paid me"); the guest is the other side. */
  pay: (
    token: string,
    sessionToken: string,
    party: { toUserId: string } | { fromUserId: string },
    currency: string,
    amountSubunits: number,
    expenseId: string | null,
    requestId: string,
  ) => post<GroupWriteResult>('group-pay', {
    token, sessionToken, ...party, currency, amountSubunits, expenseId, requestId,
    ...(expenseId === null ? { net: true } : {}),
  }),
  create: (token: string, sessionToken: string, expense: NewExpense) =>
    post<GroupWriteResult>('group-expense-create', { token, sessionToken, ...expense }),
  edit: (token: string, sessionToken: string, edit: ExpenseEdit) =>
    post<GroupWriteResult>('group-expense-edit', { token, sessionToken, ...edit }),
  undo: (token: string, sessionToken: string, editId: string) =>
    post<GroupWriteResult>('group-expense-undo', { token, sessionToken, editId }),
  addMember: (token: string, sessionToken: string, name: string) =>
    post<MemberAddResult>('group-member-add', { token, sessionToken, name }),
  /** Attach (or, with `file` null, take off) the screenshot on a payment the guest is in. */
  paymentProof: (token: string, sessionToken: string, settlementId: string, file: ProofFile | null) =>
    post<{ ok: boolean; proof: { id: string; url: string } | null }>('group-payment-proof', { token, sessionToken, settlementId, file }),
};
