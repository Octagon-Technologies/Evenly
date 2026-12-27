/**
 * The web group page's state (docs/features/web-group-page.md): the whole group, from the guest's seat,
 * after the `/j/` page has decided who they are.
 *
 * Reads are one `group-view` call; every write goes through the `web-claim` group actions and is followed
 * by a fresh read. No optimistic writes (WEB_CLAIM_SPEC.md §6): `busy` while a write is in flight, and a
 * write that did not land says so instead of showing a number that is not true.
 */

import {
  ApiError,
  groupApi,
  type BlockingPayment,
  type ExpenseEdit,
  type GroupExpense,
  type GroupPayment,
  type GroupView,
  type ProofFile,
  type GroupWriteResult,
  type NewExpense,
  type ScanReceipt,
  type ScanSummary,
} from './api.ts';
import { toScanPage } from './receiptImage.ts';
import { buildDirectedBalances, myDebts, netByPair, type Debt, type NetDebt, type OpenShare } from './money/balances.ts';
import { capture } from './analytics.ts';

export type GroupPhase = 'loading' | 'ready' | 'gone' | 'failed';

/** The viewer's position on one expense, the same rule as the app's `personalStake`. */
export interface Stake {
  owedToMe: boolean;
  subunits: number;
}

export class GroupStore {
  phase = $state<GroupPhase>('loading');
  view = $state<GroupView | null>(null);
  busy = $state(false);

  readonly token: string;
  sessionToken: string;

  /**
   * [initial] is a `group-view` the caller already read with this same session (the `/j/` page's one call
   * for a returning guest), so the page draws at once instead of asking for the same thing again.
   */
  constructor(token: string, sessionToken: string, initial: GroupView | null = null) {
    this.token = token;
    this.sessionToken = sessionToken;
    if (initial) {
      this.view = initial;
      this.phase = 'ready';
    }
  }

  me = $derived(this.view?.me.userId ?? '');

  names = $derived(new Map((this.view?.members ?? []).map((m) => [m.userId, m.name])));

  debts = $derived.by<{ iOwe: NetDebt[]; owedToMe: NetDebt[]; even: NetDebt[] }>(() => {
    const open: OpenShare[] = [];
    for (const e of this.view?.expenses ?? []) {
      if (!e.payerUserId) continue;
      for (const s of e.shares) {
        if (s.userId === e.payerUserId) continue;
        open.push({ payerUserId: e.payerUserId, participantUserId: s.userId, currency: e.currency, remainingSubunits: s.remainingSubunits });
      }
    }
    // Money paid ahead is a debt the other way until a bill uses it.
    for (const x of this.view?.extras ?? []) {
      open.push({ payerUserId: x.fromUserId, participantUserId: x.toUserId, currency: x.currency, remainingSubunits: x.leftSubunits });
    }
    return myDebts(netByPair(buildDirectedBalances(open)), this.me);
  });

  /**
   * Itemized bills the viewer has not claimed on yet, while some line still has a serving nobody holds
   * (scenario 4). A fully claimed bill is never prompted, whoever claimed it: there is nothing left to pick.
   */
  waiting = $derived(
    (this.view?.expenses ?? []).filter(
      (e) =>
        e.splitMode === 'ITEMIZED' &&
        this.view?.billTokens[e.id] &&
        !e.iClaimed &&
        !e.iAmDone &&
        (e.openLines ?? 1) > 0,
    ),
  );

  /**
   * Itemized bills the viewer is on that have no split to add up, so no balance includes them. The server
   * withholds an itemized split when its lines do not add up to the total, or when nobody has picked yet;
   * without this the Balances tab would call that "All settled".
   */
  uncounted = $derived(
    (this.view?.expenses ?? []).filter(
      (e) => e.splitMode === 'ITEMIZED' && e.shares.length === 0 && this.involved(e) && (e.iClaimed || !e.iAmDone),
    ),
  );

  name(userId: string | null | undefined): string {
    if (!userId) return 'Someone';
    if (userId === this.me) return 'You';
    return this.names.get(userId) ?? 'Someone';
  }

  /** Paid for it, holds a share of it, or was listed on the bill: drawn as the left-edge strip. */
  involved(e: GroupExpense): boolean {
    const me = this.me;
    return e.payerUserId === me || e.shares.some((s) => s.userId === me) || e.participantIds.includes(me);
  }

  stake(e: GroupExpense): Stake | null {
    const me = this.me;
    if (e.shares.length === 0) return null;
    if (e.payerUserId === me) {
      const owed = e.shares.filter((s) => s.userId !== me).reduce((t, s) => t + Math.max(s.remainingSubunits, 0), 0);
      return owed > 0 ? { owedToMe: true, subunits: owed } : null;
    }
    const mine = e.shares.filter((s) => s.userId === me).reduce((t, s) => t + Math.max(s.remainingSubunits, 0), 0);
    return mine > 0 ? { owedToMe: false, subunits: mine } : null;
  }

  /** Settled once the shares cover the bill and everyone but the payer has paid it all back. */
  settled(e: GroupExpense): boolean {
    if (e.shares.length === 0) return false;
    if (e.shares.reduce((t, s) => t + s.owedSubunits, 0) < e.amountSubunits) return false;
    return e.shares.filter((s) => s.userId !== e.payerUserId).every((s) => s.remainingSubunits <= 0);
  }

  billToken(e: GroupExpense): string | null {
    return this.view?.billTokens[e.id] ?? null;
  }

  editsFor(expenseId: string) {
    return (this.view?.edits ?? []).filter((x) => x.expenseId === expenseId);
  }

  /** The payments that put money on [expenseId], with what each put there, newest first. */
  paymentsOn(expenseId: string): Array<{ payment: GroupPayment; here: number }> {
    const out: Array<{ payment: GroupPayment; here: number }> = [];
    for (const p of this.view?.payments ?? []) {
      const here = (p.applied ?? []).filter((a) => a.expenseId === expenseId).reduce((t, a) => t + a.subunits, 0);
      if (here > 0) out.push({ payment: p, here });
    }
    return out;
  }

  /** The smaller side of a netted payment: no money moved on it, so it has no screenshot of its own. */
  cancelRow(p: GroupPayment): boolean {
    return !!p.linkId && (this.view?.payments ?? []).some(
      (x) => x.linkId === p.linkId && x.fromUserId === p.toUserId && x.amountSubunits > p.amountSubunits,
    );
  }

  /** Only the two people in a payment may attach or change its screenshot (same rule as the app). */
  inPayment(p: GroupPayment): boolean {
    return !this.cancelRow(p) && !this.view?.readOnly && (p.fromUserId === this.me || p.toUserId === this.me);
  }

  /** False when the group on screen may be out of date: the read failed and the old one was kept. */
  async load(): Promise<boolean> {
    if (this.phase === 'gone') return false;
    if (!this.view) this.phase = 'loading';
    try {
      const view = await groupApi.view(this.token, this.sessionToken);
      if ((this.phase as GroupPhase) === 'gone') return false;
      this.view = view;
      this.phase = 'ready';
      return true;
    } catch (e) {
      if (e instanceof ApiError && (e.isTerminal || e.code === 'SESSION_REQUIRED')) this.#markGone();
      else if (!this.view) this.phase = 'failed';
      return false;
    }
  }

  #paymentRequests = new Map<string, string>();

  paymentRequestId(debt: Debt, amountSubunits: number, expenseId: string | null): string {
    const key = this.#paymentRequestKey(debt, amountSubunits, expenseId);
    const pending = this.#paymentRequests.get(key) ?? this.#readPaymentRequest(key);
    if (pending) return pending;
    const id = crypto.randomUUID();
    this.#paymentRequests.set(key, id);
    try { sessionStorage.setItem(key, id); } catch { /* The current page can still retry without storage. */ }
    return id;
  }

  #paymentRequestKey(debt: Debt, amountSubunits: number, expenseId: string | null): string {
    return 'evenly:group-payment:' + JSON.stringify(
      [this.token, debt.debtorUserId, debt.creditorUserId, debt.currency, amountSubunits, expenseId ?? 'net'],
    );
  }

  #readPaymentRequest(key: string): string | null {
    try { return sessionStorage.getItem(key); } catch { return null; }
  }

  /** Record the ledger entry: one bill's payment, or with no [expenseId] the pair's difference. The screenshot belongs to a separate write against its saved ID. */
  async pay(
    debt: Debt, amountSubunits: number, expenseId: string | null, requestId: string,
  ): Promise<{ problem: string | null; settlementId: string | null }> {
    let settlementId: string | null = null;
    const problem = await this.#write(async () => {
      const received = debt.creditorUserId === this.me;
      const party = received ? { fromUserId: debt.debtorUserId } : { toUserId: debt.creditorUserId };
      const res = await groupApi.pay(this.token, this.sessionToken, party, debt.currency, amountSubunits, expenseId, requestId);
      const key = this.#paymentRequestKey(debt, amountSubunits, expenseId);
      this.#paymentRequests.delete(key);
      try { sessionStorage.removeItem(key); } catch { /* The in-memory request was already cleared. */ }
      if (!res.ok) return refusal(res);
      settlementId = res.settlementId ?? null;
      capture(received ? 'group_web_payment_received' : 'group_web_paid', {});
      return null;
    });
    return { problem, settlementId };
  }

  /** Attach (replace) or, with [file] null, remove a payment's screenshot. */
  async setProof(settlementId: string, file: ProofFile | null): Promise<string | null> {
    return this.#write(async () => {
      const res = await groupApi.paymentProof(this.token, this.sessionToken, settlementId, file);
      if (!res.ok) return "That didn't go through. Try again.";
      if (file) capture('group_web_proof_added', {});
      return null;
    });
  }

  async create(expense: NewExpense): Promise<{ problem: string | null; billToken: string | null }> {
    let billToken: string | null = null;
    const problem = await this.#write(async () => {
      const res = await groupApi.create(this.token, this.sessionToken, expense);
      if (!res.ok) return refusal(res);
      billToken = res.billToken ?? null;
      capture('group_web_expense_added', { mode: expense.splitMode });
      return null;
    });
    return { problem, billToken };
  }

  /** [payments] is set, with no problem, when the payer can only change by removing them. */
  async edit(edit: ExpenseEdit): Promise<{ problem: string | null; payments: BlockingPayment[] | null }> {
    let payments: BlockingPayment[] | null = null;
    const problem = await this.#write(async () => {
      const res = await groupApi.edit(this.token, this.sessionToken, edit);
      if (res.reason === 'PAYMENTS' && res.payments?.length) {
        payments = res.payments;
        return null;
      }
      if (!res.ok) return refusal(res);
      capture('group_web_expense_edited', {});
      return null;
    });
    return { problem, payments };
  }

  /** The members bar's "+ Add": someone by name, as a placeholder the app can later link to an account. */
  async addMember(name: string): Promise<string | null> {
    return this.#write(async () => {
      const res = await groupApi.addMember(this.token, this.sessionToken, name);
      if (res.ok) {
        capture('group_web_member_added', {});
        return null;
      }
      if (res.reason === 'NAME_TAKEN') return `${res.name ?? name} is already in the group. Add a last name or initial to tell them apart.`;
      return capitalise(res.detail ?? "That didn't go through. Try again.");
    });
  }

  async undo(editId: string): Promise<string | null> {
    return this.#write(async () => {
      const res = await groupApi.undo(this.token, this.sessionToken, editId);
      if (!res.ok) return refusal(res);
      return null;
    });
  }

  /**
   * Reads a receipt for the add-expense form. Nothing is saved: the form fills in and the guest checks it.
   * Every way it can fail ends in a sentence that says to type it in, so a scan is never a dead end.
   */
  async scan(
    files: File[],
    mode: 'summary' | null,
  ): Promise<{ summary?: ScanSummary; receipt?: ScanReceipt; verified?: boolean; problem?: string }> {
    this.busy = true;
    try {
      const pages = (await Promise.all(files.slice(0, 4).map(toScanPage))).filter((p) => p !== null);
      if (pages.length === 0) return { problem: "That file isn't a photo or a PDF. Try another, or type it in." };
      const res = await groupApi.scan(this.token, this.sessionToken, pages, mode);
      capture('group_web_receipt_scanned', { mode: mode ?? 'items', pages: pages.length });
      if (res.configured === false) return { problem: "Receipt scanning isn't available right now. Type it in instead." };
      if (res.noReceipt || (!res.summary && !res.receipt)) {
        return { problem: "Couldn't find a receipt in that. Try a clearer photo, or type it in." };
      }
      return { summary: res.summary, receipt: res.receipt, verified: res.verified };
    } catch (e) {
      if (e instanceof ApiError && e.status === 429) {
        return { problem: "That's a lot of scans for now. Try again later, or type it in." };
      }
      if (e instanceof ApiError && e.code === 'NETWORK') {
        return { problem: "That didn't go through. Check your connection and try again." };
      }
      return { problem: "Couldn't read that one. Try a clearer photo, or type it in." };
    } finally {
      this.busy = false;
    }
  }

  #markGone(): void {
    this.view = null;
    this.phase = 'gone';
  }

  async #write(run: () => Promise<string | null>): Promise<string | null> {
    if (this.busy) return 'Wait for the current action to finish.';
    this.busy = true;
    try {
      const problem = await run();
      // Reload either way: a refusal like STALE means the page is showing old numbers.
      await this.load();
      return problem;
    } catch (e) {
      if (e instanceof ApiError && e.code === 'CLAIMED_ELSEWHERE') {
        await this.load();
        return 'This name is linked to an Evenly account now. Make changes in the app.';
      }
      if (e instanceof ApiError && (e.isTerminal || e.code === 'SESSION_REQUIRED')) {
        this.#markGone();
        return 'This group session has ended. Open the invite link to rejoin.';
      }
      return e instanceof ApiError && e.code === 'NETWORK'
        ? "That didn't go through. Check your connection and try again."
        : "That didn't go through. Try again.";
    } finally {
      this.busy = false;
    }
  }
}

function refusal(res: GroupWriteResult): string {
  switch (res.reason) {
    case 'ABOVE_CEILING':
      return "That's more than is still owed.";
    case 'NOT_OWED':
      return 'Nothing is owed between you two right now.';
    case 'STALE':
      return 'Someone changed this while you were editing. These are the latest numbers.';
    case 'CHANGED_SINCE':
      return "This can't be undone: it was changed again after that.";
    case 'UNSUPPORTED':
      return 'This one is split by items. Change the items on the bill itself.';
    case 'NOT_A_MEMBER':
      return "Someone on this expense isn't in the group anymore. Take them off and try again.";
    case 'NAME_TAKEN':
      return `${res.detail ?? 'That name'} is already in the group, and two people can't have the same name. Pick them from the list, or add a last name or initial.`;
    case 'INVALID':
      return capitalise(res.detail ?? 'Something is missing.');
    case 'GONE':
      return 'That expense was deleted.';
    default:
      return "That didn't go through. Try again.";
  }
}

function capitalise(s: string): string {
  return s ? s[0].toUpperCase() + s.slice(1) + (s.endsWith('.') ? '' : '.') : s;
}
