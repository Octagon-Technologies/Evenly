/**
 * The whole app's state, and the only place that talks to `api.ts`.
 *
 * Three rules from the spec are enforced here rather than in the screens, because a screen is easy
 * to forget and this file is not:
 *
 * - **Serving taps show at once; nothing else does** (decided 2026-12-11, replacing §6's "no optimistic
 *   writes" for this one path). A friend at the table taps again when a tap seems to do nothing, so a
 *   tap redraws before the server answers, rapid taps on one line merge into one save of its latest
 *   state, and a refused save puts the line back and says so. "Saving…" shows until the server has every
 *   tap, "I'm done" waits for them, and leaving the page with taps unsent asks first: the guest still never
 *   walks away believing a claim landed that did not. Every other write still awaits the server.
 * - **Poll, never subscribe** (§6). The realtime doorbell is membership-RLS-scoped and an anonymous
 *   browser cannot subscribe to it, so `watchChanges` asks for its version every 3s while the tab is
 *   visible and re-reads the bill only when it moved; immediately on focus, never hidden.
 * - **Money is computed here, from rows** (§2.10). The server never returns a total.
 */

import { billIntent } from './billIntent.ts';
import {
  api,
  inviteApi,
  groupApi,
  ApiError,
  type BillEditRequest,
  type BillEditResult,
  type BillHeader,
  type BillResponse,
  type Candidate,
  type EditKind,
  type GroupView,
  type MyPayments,
  type PaymentWriteResult,
} from './api.ts';
import { capitalizeName, money } from './format.ts';
import { clearSessionToken, replaceSessionAliases, saveInviteSession, saveSessionToken, tokenForBill, tokenForGroup } from './session.ts';
import { splitBill, toSplitInput, type BillResult, type ItemStatus } from './money/index.ts';
import { buildChanges, buildLines, claimProgress, withPendingServings, servingSnapshot, takeOff, type ServingSnapshot, type ChangeView, type LineView } from './lines.ts';
import { watchChanges } from './changePoll.ts';
import { capture } from './analytics.ts';
import { openInPlace, type FinishedPicks } from './navigate.ts';
import { peekBill, pendingBill, putBill } from './prefetch.ts';

export type Phase =
  | 'loading'
  | 'pick_name'
  | 'name_entry'
  | 'welcome_back'
  | 'claiming'
  | 'summary'
  | 'expired'
  | 'gone'
  | 'claimed_elsewhere'
  | 'no_token';

export class ClaimStore {
  billToken = $state('');
  /** Set only when a group guest reads/edits an expense through their invite scope. */
  expenseScope = $state<string | undefined>(undefined);
  editNotice = $state<string | null>(null);
  changesOpen = $state(false);
  editingMoney = $state(false);
  #changedUndo = $state<string[]>([]);
  #addedUnassigned = new Set<string>();
  get refusedUndoIds() { return this.#changedUndo; }
  get writable() { return !!this.identity && !!this.sessionToken && !this.editNotice && !['gone', 'expired', 'claimed_elsewhere'].includes(this.phase); }

  phase = $state<Phase>('loading');
  header = $state<BillHeader | null>(null);
  candidates = $state<Candidate[]>([]);
  identity = $state<{ userId: string; name: string } | null>(null);
  /** The bill as the server last answered. */
  #serverBill = $state.raw<BillResponse | null>(null);
  /** Serving taps the server has not confirmed yet, the latest per line. Replaced, never mutated, so a
   *  save can tell whether a newer tap arrived while it was in flight by comparing references. */
  #pending = $state.raw<Record<string, string[][]>>({});
  /** The bill everything on screen reads: the server's, with unsent taps on top. */
  bill = $derived<BillResponse | null>(this.#serverBill ? withPendingServings(this.#serverBill, this.#pending) : null);
  /** True while any tap is on its way; drives "Saving…". */
  saving = $derived(Object.keys(this.#pending).length > 0);
  /** Lines with a save in flight, and the promise of each, so "I'm done" can wait for them. */
  #inflight = new Map<string, Promise<void>>();
  #expected = new Map<string, ServingSnapshot>();
  /** Moves on every save that lands, so a read that started before it cannot put older rows back. */
  #writeSeq = 0;
  // A separate retry per line. Done, a poll or a tap on a different line cannot dismiss it.
  #failed = $state.raw<Record<string, { itemId: string; servings: string[][]; message: string; expected?: ServingSnapshot }>>({});
  get failedSave() { return Object.values(this.#failed)[0] ?? null; }

  #error = $state<string | null>(null);
  get error() { return this.failedSave?.message ?? this.#error; }
  set error(value: string | null) { this.#error = value; }

  /** Set while a write is in flight, so buttons can show they are working. */
  busy = $state(false);
  repairUndo = $state.raw<{ message: string; run: () => Promise<void> } | null>(null);
  #undoTimer: ReturnType<typeof setTimeout> | undefined;

  #offerUndo(message: string, run: () => Promise<void>) {
    clearTimeout(this.#undoTimer);
    this.repairUndo = { message, run };
    this.#undoTimer = setTimeout(() => { this.repairUndo = null; }, 5000);
  }

  async undoRepair() {
    if (this.busy) return;
    const action = this.repairUndo;
    this.repairUndo = null;
    if (action) await action.run();
  }

  async #saveRepair(itemId: string, expected: ServingSnapshot, next: string[][], undo = false): Promise<boolean> {
    try {
      const res = await api.servings(this.billToken, this.sessionToken!, itemId, next, expected, undo, this.expenseScope);
      this.#writeSeq++;
      if (res.bill) this.#applyBill(res.bill);
      else await this.refresh();
      if (!res.ok || res.stale) {
        this.error = "The servings changed. Check the latest picks and try again.";
        return false;
      }
      return true;
    } catch (e) {
      await this.refresh();
      throw e;
    }
  }

  async takeOffServing(line: LineView, index: number) {
    if (this.busy || this.saving || line.status !== 'OVERCLAIMED') return;
    const before = servingSnapshot(line);
    const next = takeOff(before.slots, index);
    await this.#write(async () => {
      if (await this.#saveRepair(line.itemId, before, next)) {
        this.#offerUndo('Serving taken off', async () => {
          await this.#write(() => this.#saveRepair(line.itemId, { quantity: before.quantity, slots: next }, before.slots, true), false);
        });
      }
    }, undefined);
  }

  async restoreServingQuantity(line: LineView) {
    if (this.busy || this.saving || line.status !== 'OVERCLAIMED') return;
    const before = servingSnapshot(line);
    await this.#write(async () => {
      try {
        const res = await api.edit(this.billToken, this.sessionToken!, {
          kind: 'REQUANTITY', itemId: line.itemId, quantity: line.assigned, expected: before,
        }, this.expenseScope);
        await this.refresh();
        if (!res.ok || res.stale) {
          this.error = "The servings changed. Check the latest picks and try again.";
          return;
        }
        this.#offerUndo(`${line.label} is ${line.assigned} servings again.`, async () => {
          await this.#write(async () => {
            try {
              const undo = await api.undo(this.billToken, this.sessionToken!, res.editId, { quantity: line.assigned, slots: before.slots }, this.expenseScope);
              await this.refresh();
              if (!undo.ok || undo.stale) this.error = "The servings changed. Check the latest picks and try again.";
            } catch (e) {
              await this.refresh();
              throw e;
            }
          }, undefined);
        });
      } catch (e) {
        await this.refresh();
        throw e;
      }
    }, undefined);
  }

  /** Set once "I'm done" has been sent, so the summary can offer to undo it. */
  doneAt = $state<number | null>(null);

  sessionToken = $state<string | null>(null);

  /** Which screen led into the claim list, so the phone's Back returns there (`App.svelte`). Welcome back is
   *  a screen to return to; "Who are you?" is reached again only by letting go of the name. */
  /** How the claim list was reached, which decides what Back does there. 'group' is the group page's
   *  "Pick items" by someone it already knows: Back returns to the group and keeps the name. */
  claimEntry = $state<'welcome_back' | 'who' | 'group' | null>(null);
  /** Opened from the group page's "Pick items" (`?from=group`): a known guest skips welcome back, once. */
  #fromGroup = typeof location !== 'undefined' && new URLSearchParams(location.search).get('from') === 'group';
  /** The same fact, kept: the group page's own "Pick items" must reach the items, never bounce back to the group. */
  #openedFromGroup = this.#fromGroup;
  /** Set when the page underneath owns the name (the group page): letting go of it is that page's to finish. */
  #onRelease: (() => void) | null = null;
  /** A read already on its way when the page opened; the first refresh uses it instead of asking again. */
  #early: Promise<BillResponse> | null = null;
  /** This one bill as the group page has it, so "Edit" opens drawn. */
  details = $state.raw<GroupView | null>(null);

  #stopWatching: (() => void) | null = null;
  #onLeave = (e: BeforeUnloadEvent) => {
    if (this.saving || this.failedSave) e.preventDefault();
  };

  /** The money engine's verdict on the current rows. Recomputed whenever the bill changes.
   *
   *  Straight off the rows, with nothing folded in. A guest's edit is a real line the moment she makes
   *  it (§2.7), so E19 holds by construction: her total includes it because it is there. The earlier
   *  version synthesised provisional lines from undecided proposals, and that whole idea goes with the
   *  approval gate — synthesising one now would count the same money twice. */
  split = $derived<BillResult | null>(this.bill ? splitBill(toSplitInput(this.bill)) : null);

  itemStatus = $derived<Record<string, ItemStatus>>(
    Object.fromEntries((this.split?.items ?? []).map((i) => [i.itemId, i.status])),
  );

  lines = $derived<LineView[]>(
    this.bill
      ? buildLines({
          bill: this.bill,
          myUserId: this.identity?.userId ?? null,
          perItemByUser: this.split?.perItemByUser ?? {},
          itemStatus: this.itemStatus,
        })
      : [],
  );

  progress = $derived(claimProgress(this.lines));

  /** The bill's change log, oldest first. Empty on the overwhelming majority of bills. */
  changes = $derived<ChangeView[]>(this.bill ? buildChanges(this.bill, this.identity?.userId ?? null) : []);

  /** Set when this guest just lost a payer race (E25), so the page can say who won. */
  payerNotice = $state<string | null>(null);
  /** The guest's own payments on this bill (one-time-splits B4); null until loaded. */
  myPayments = $state<MyPayments | null>(null);
  /** Bumped on every payments read and write, so a poll that started before a write cannot land after
   *  it and put the old numbers back. */
  #paymentsSeq = 0;

  /** Whether the person holding this browser is currently the bill's payer. */
  get iAmPayer(): boolean {
    return Boolean(this.identity && this.bill?.payer.userId === this.identity.userId);
  }

  /** What I owe, broken into parts, so the summary can explain the number instead of asserting it. */
  myBreakdown = $derived(
    this.identity && this.split ? (this.split.breakdownByUser[this.identity.userId] ?? null) : null,
  );

  /** An even or by-amount bill: nothing to claim, each share is already decided (one-time-splits A3). */
  sharesOnly = $derived(Boolean(this.bill && this.bill.items.length === 0 && (this.bill.fixedShares ?? []).length > 0));

  myTotalSubunits = $derived(
    !this.identity
      ? 0
      : this.sharesOnly
        ? (this.bill?.fixedShares?.find((s) => s.userId === this.identity?.userId)?.owedSubunits ?? 0)
        : this.split
          ? (this.split.owedByUser[this.identity.userId] ?? 0)
          : 0,
  );

  /** A quick split names the payer on its pages instead of a group the guest has never heard of. */
  get isQuickSplit(): boolean {
    return this.header?.kind === 'quick';
  }

  currency = $derived(this.bill?.expense.currency ?? this.header?.currency ?? 'USD');

  /** Every screen offers this (E4); E5 — one phone passed around a table — is why it is never hidden. */
  get canRelease(): boolean {
    return Boolean(this.sessionToken && this.identity);
  }

  get peopleOnBill(): Array<{ userId: string; name: string }> {
    return (this.bill?.participants ?? []).map((p) => ({ userId: p.userId, name: p.name }));
  }

  // ── lifecycle ────────────────────────────────────────────────────────────────────────────

  async start(billToken: string | null): Promise<void> {
    if (!billToken) {
      this.phase = 'no_token';
      return;
    }
    this.billToken = billToken;
    await this.resolve();
  }

  /**
   * Opens the bill over the group page for someone it already knows, with no loader: the claim list draws from what
   * the group page holds (the header, and the rows if they were prefetched) while the server is asked for the rest.
   */
  openFromGroup(from: {
    billToken: string;
    sessionToken: string;
    identity: { userId: string; name: string };
    header: BillHeader;
    /** The group's version, below which prefetched rows are too old to start from. */
    version: number;
    details: GroupView | null;
    onhome?: () => void;
    /** "I'm done": the page underneath takes over and closes this one. */
    ondone?: (picks: FinishedPicks) => Promise<void>;
    onrelease: () => void;
  }): void {
    this.billToken = from.billToken;
    this.sessionToken = from.sessionToken;
    this.identity = from.identity;
    this.header = from.header;
    this.details = from.details;
    this.#onRelease = from.onrelease;
    this.#closeGroupBill = from.onhome;
    this.#onDone = from.ondone;
    this.#fromGroup = false;
    this.#openedFromGroup = true;
    const bill = peekBill(from.billToken, from.version);
    if (bill) this.#applyBill(bill);
    else this.#early = pendingBill(from.billToken);
    this.claimEntry = 'group';
    this.phase = 'claiming';
    this.#viewed = true;
    capture('claim_page_viewed');
    this.startPolling();
    void this.#confirm();
  }

  /** What `resolve` settles before the page on a cold link, asked behind the page instead: that the session still
   *  stands, and that this guest is listed on the bill (`resolve` adds them). */
  async #confirm(): Promise<void> {
    const session = this.sessionToken;
    const read = this.refresh();
    try {
      const res = await api.resolve(this.billToken, session);
      // The guest let go of the name, or left, while this was out.
      if (this.sessionToken !== session || this.phase === 'loading') return;
      this.header = res.header;
      if (res.state === 'welcome_back') {
        this.identity = res.identity;
        saveSessionToken(this.billToken, res.header.groupName, session!);
        await read;
        if (this.bill && !this.bill.participants.some((p) => p.userId === res.identity.userId)) await this.refresh();
        return;
      }
      this.stopPolling();
      if (res.state === 'claimed_elsewhere') {
        this.phase = 'claimed_elsewhere';
        return;
      }
      this.sessionToken = null;
      this.identity = null;
      this.candidates = res.state === 'pick_name' ? res.candidates : [];
      this.phase = res.state;
    } catch (e) {
      // Anything short of a dead link is the bill read's to report.
      if (e instanceof ApiError && e.isTerminal) this.#handle(e);
    }
  }

  /** Opens a one-time bill over "Your groups" with the session this phone holds on it. The bill is read alongside
   *  `resolve` rather than after it. */
  async openFromHome(billToken: string): Promise<void> {
    this.#openedFromGroup = true;
    this.#early = api.bill(billToken);
    // Unhandled until the refresh that uses it.
    this.#early.catch(() => {});
    await this.start(billToken);
  }

  /** The layer closed. Picks still on their way finish behind the page underneath, which is told what to say if one
   *  was refused: this screen, with its "Try again", is gone. */
  async leave(): Promise<string | null> {
    this.#stopWatching?.();
    this.#stopWatching = null;
    await this.whenSaved();
    const failed = this.failedSave;
    this.stopPolling();
    if (!failed) return null;
    const label = this.#serverBill?.items.find((i) => i.id === failed.itemId)?.label ?? 'A line';
    return `"${label}" didn't save. Open the bill to try again.`;
  }

  /**
   * The landing branch (§3.1), and the two-step dance §2.2 needs: a stored token filed under this
   * bill resolves in one call; otherwise resolve cold, learn the group name, and try that group's
   * token. A brand-new guest costs one call either way.
   */
  /** Guards claim_page_viewed to once per store instance — resolve() re-runs after a lost claim race
   *  and after release(), and neither is a fresh page view. */
  #viewed = false;

  async resolve(): Promise<void> {
    if (!this.#viewed) {
      this.#viewed = true;
      capture('claim_page_viewed');
    }
    const stored = tokenForBill(this.billToken);
    try {
      let res = await api.resolve(this.billToken, stored);
      if (stored && (res.state === 'welcome_back' || res.state === 'claimed_elsewhere')) this.sessionToken = stored;
      // The group filing is the name picked last on any of this group's pages, so it wins over an older
      // filing for this one bill, and over one the server no longer knows (the name is picked once per group).
      const byGroup = tokenForGroup(res.header.groupName);
      if (byGroup && byGroup !== stored) {
        const second = await api.resolve(this.billToken, byGroup);
        if (second.state === 'welcome_back' || second.state === 'claimed_elsewhere') {
          res = second;
          this.sessionToken = byGroup;
        }
      }

      this.header = res.header;
      this.error = null;
      switch (res.state) {
        case 'welcome_back':
          this.identity = res.identity;
          if (this.sessionToken) saveSessionToken(this.billToken, res.header.groupName, this.sessionToken);
          // A group bill's link opens the group for someone it already knows, as the invite link does.
          if (this.#toGroupPage()) break;
          if (this.#fromGroup) {
            // They picked their name on the group page and tapped "Pick items": go straight to the items.
            this.#fromGroup = false;
            await this.enterClaiming('group');
            if (this.phase === 'claiming') break;
          }
          this.phase = 'welcome_back';
          if (res.header.itemCount) void this.#loadHome();
          break;
        case 'pick_name':
          this.candidates = res.candidates;
          this.phase = 'pick_name';
          capture('web_candidates_shown', { candidate_count: res.candidates.length });
          break;
        case 'name_entry':
          this.candidates = [];
          this.phase = 'name_entry';
          break;
        case 'claimed_elsewhere':
          // E10: the payer merged this placeholder into a real account mid-claim. Her claims stand;
          // this browser just stops being her.
          this.phase = 'claimed_elsewhere';
          break;
      }
    } catch (e) {
      this.#handle(e);
    }
  }

  directSummary = $state(false);

  async #loadHome(): Promise<void> {
    await this.refresh();
    if (this.phase === 'welcome_back' && !this.iAmPayer && this.myTotalSubunits > 0) {
      await this.loadPayments();
    }
  }

  async openSummary(): Promise<void> {
    if (this.busy || this.phase !== 'welcome_back') return;
    if (!this.bill) await this.enterClaiming();
    if (!this.bill || (this.phase !== 'welcome_back' && this.phase !== 'claiming')) return;
    this.claimEntry = 'welcome_back';
    this.directSummary = true;
    this.phase = 'summary';
    this.startPolling();
  }

  async goHome(): Promise<void> {
    const phase = this.phase;
    await this.whenSaved();
    if (this.phase !== phase || this.failedSave || this.busy || phase === 'welcome_back') return;
    if (this.claimEntry === 'group') {
      if (this.#closeGroupBill) this.#closeGroupBill();
      else {
        this.#openedFromGroup = false;
        this.#toGroupPage();
      }
      return;
    }
    this.backToWelcome();
  }

  #closeGroupBill?: () => void;
  #onDone?: (picks: FinishedPicks) => Promise<void>;

  /** Enters the claim list and starts polling. */
  async enterClaiming(from?: 'group'): Promise<void> {
    // Read the bill before switching screens: switching first rendered the claim list for a frame on a
    // shares-only bill (no bill yet, so not known to be shares-only) before the right page replaced it.
    // A group bill's link opens the group once the guest has a name; only a quick split's stays on the bill.
    if (this.#onRelease && this.phase === 'loading') return;
    if (!from && this.#toGroupPage()) return;
    if (this.busy || this.switchingFrom) return;
    const phase = this.phase;
    const entry = from ?? (this.phase === 'welcome_back' ? 'welcome_back' : 'who');
    this.busy = true;
    try {
      if (entry !== 'welcome_back' || !this.bill) await this.refresh();
    } finally {
      this.busy = false;
    }
    if (!this.bill || this.phase !== phase) return;
    this.directSummary = false;
    this.claimEntry = entry;
    this.phase = 'claiming';
    this.startPolling();
  }

  /**
   * Every link into a group lands on the group (owner, 2026-12-18): a group bill's `/b/` link asks "Who are
   * you?" and then opens the group page (`/j/<group token>`), where this bill waits under "Needs your pick"
   * with everything else in the group. The session is already filed under the group's name
   * (`saveSessionToken`), so the group page recognises the guest without asking again. `replace`, not a new
   * entry: Back from the group must not land on this bill's "Who are you?" and send them round again.
   * A quick split (`/s/`) has no group to open and stays the one-time bill page; the group page's own
   * "Pick items" (`?from=group`) comes here on purpose and stays too. False when nothing was opened.
   */
  #toGroupPage(picks: FinishedPicks | null = null): boolean {
    const groupToken = this.header?.kind === 'group' ? this.header.groupToken : null;
    if (!groupToken || this.#openedFromGroup || !this.sessionToken || typeof location === 'undefined') return false;
    // Filed under the invite link too, so the group page opens on its one-call path rather than first
    // asking with no session, finding the group filing, and asking again (`JoinStore.#openKnownGuest`).
    if (this.header) saveInviteSession(groupToken, this.header.groupName, this.sessionToken);
    this.stopPolling();
    this.phase = 'loading';
    capture('bill_link_opened_group');
    openInPlace(`/j/${encodeURIComponent(groupToken)}`, picks);
    return true;
  }

  /** The phone's Back on the claim list after welcome back: that screen again, with nothing let go of. */
  backToWelcome(): void {
    this.directSummary = false;
    this.claimEntry = null;
    this.stopPolling();
    this.phase = 'welcome_back';
    if (this.header?.itemCount) void this.#loadHome();
  }

  /** The phone's Back on the summary: the claim list again. Local only, like reopening a screen in the app:
   *  the done flag stays until the guest changes something or taps "Change what I claimed". */
  backToClaiming(): void {
    this.directSummary = false;
    if (this.phase === 'summary') this.phase = 'claiming';
  }

  async refresh(): Promise<void> {
    // Payments live behind their own call, so a poll that only re-reads the bill leaves "what you
    // owe" frozen after the payer records a payment or edits the bill in the app. Once the pay row
    // has loaded them, every poll re-reads them alongside the bill.
    if (this.phase === 'summary' && this.iAmPayer) void this.loadPayerDetails();
    if (this.phase !== 'welcome_back' && (this.myPayments || (this.phase === 'summary' && !this.iAmPayer))) {
      void this.loadPayments();
    }
    const session = this.sessionToken;
    try {
      // A save that lands while this read is out carries newer rows than it; read again rather than
      // put the older ones back (one retry, then the next check picks it up).
      for (let attempt = 0; attempt < 2; attempt++) {
        const seq = this.#writeSeq;
        const early = this.#early;
        this.#early = null;
        const bill = await (early?.catch(() => this.readBill()) ?? this.readBill());
        if (session !== this.sessionToken) return;
        if (seq !== this.#writeSeq) continue;
        this.#applyBill(bill);
        // A refused save's message stays until the guest acts on it; this read is what put the line back.
        if (!this.failedSave) this.error = null;
        return;
      }
    } catch (e) {
      if (this.sessionToken === session) this.#handle(e);
    }
  }

  #applyBill(bill: BillResponse): void {
    if (this.#serverBill?.version !== undefined && bill.version !== undefined && bill.version < this.#serverBill.version) return;
    this.#serverBill = bill;
    if (!this.expenseScope) putBill(this.billToken, bill);
    if (this.header) this.header = {
      ...this.header, title: bill.expense.title, payerName: bill.payer.name,
      itemCount: bill.items.length, totalSubunits: bill.expense.amountSubunits ?? this.header.totalSubunits,
    };
    const me = this.identity?.userId;
    this.doneAt = me ? (bill.participants.find((p) => p.userId === me)?.doneAt ?? null) : null;
  }

  startPolling(): void {
    this.stopPolling();
    this.#stopWatching = watchChanges({
      token: () => this.billToken,
      known: () => this.#serverBill?.version,
      reload: () => this.refresh(),
    });
    window.addEventListener('beforeunload', this.#onLeave);
  }

  stopPolling(): void {
    this.#stopWatching?.();
    this.#stopWatching = null;
    window.removeEventListener('beforeunload', this.#onLeave);
  }

  switchingFrom = $state<Phase | null>(null);

  async changeName(): Promise<void> {
    if (!this.identity || this.busy || this.switchingFrom) return;
    const phase = this.phase;
    this.busy = true;
    try {
      await this.whenSaved();
      if (this.failedSave) return;
      const result = await api.resolve(this.billToken, null);
      if (this.phase !== phase) return;
      if (result.state !== 'pick_name' && result.state !== 'name_entry') return;
      this.switchingFrom = phase;
      this.candidates = result.state === 'pick_name' ? result.candidates : [];
      this.error = null;
      this.stopPolling();
      this.phase = 'pick_name';
    } catch (e) {
      this.#handle(e);
    } finally {
      this.busy = false;
    }
  }

  keepName(): void {
    if (!this.switchingFrom || this.busy) return;
    this.phase = this.switchingFrom;
    this.switchingFrom = null;
    this.error = null;
    if (!this.sharesOnly && (this.phase === 'claiming' || this.phase === 'summary')) this.startPolling();
  }

  // Only a successful new binding releases the old session. A blocked name or lost race keeps it.
  async #replaceIdentity(sessionToken: string, userId: string, name: string, header: BillHeader): Promise<void> {
    const previous = this.switchingFrom ? this.sessionToken : null;
    if (previous && previous !== sessionToken) {
      try { await api.release(this.billToken, previous); } catch { /* Old token is no longer used by this browser. */ }
      ++this.#paymentsSeq;
      this.#serverBill = null;
      this.directSummary = false;
      this.myPayments = null;
      this.checkingPayments = false;
      this.details = null;
      this.doneAt = null;
      this.changesOpen = false;
      this.editNotice = null;
      this.#changedUndo = [];
      this.#addedUnassigned.clear();
      this.#pending = {};
      this.#failed = {};
      ++this.#writeSeq;
    }
    if (previous) replaceSessionAliases(previous, sessionToken);
    this.#adopt(sessionToken, userId, name, header);
    if (previous) {
      this.phase = 'claiming';
      this.switchingFrom = null;
      if (this.#onRelease) {
        this.phase = 'loading';
        this.#onRelease();
      }
    }
  }

  // ── identity ─────────────────────────────────────────────────────────────────────────────

  /**
   * "That's me" on the evidence list, or accepting a fuzzy-match suggestion while typing a new name.
   * First claim wins; the loser re-picks (E3). `source` is one of "pick_name_list" (the evidence-list
   * tap) or "name_entry_suggestion" (accepted mid-typing) — see ANALYTICS_PLAN_C_JOURNEY_AND_CLAIMING.md
   * §5a for why this exists: it's the anti-duplication design (one identity per real person) actually
   * being measured.
   */
  async claimPlaceholder(placeholderUserId: string, source: 'pick_name_list' | 'name_entry_suggestion'): Promise<{ won: boolean }> {
    if (this.switchingFrom && this.busy) return { won: false };
    if (this.switchingFrom && placeholderUserId === this.identity?.userId) {
      this.keepName();
      return { won: false };
    }
    return this.#write(async () => {
      const res = await api.claimPlaceholder(this.billToken, placeholderUserId);
      if (!res.won) {
        this.error = 'Someone already claimed that name. Pick another, or add a new one.';
        capture('web_claim_race_lost');
        if (!this.switchingFrom) await this.resolve();
        return { won: false };
      }
      await this.#replaceIdentity(res.sessionToken, res.userId, res.name, res.header);
      capture('web_identity_resolved', { outcome: 'claimed_placeholder', source });
      return { won: true };
    }, { won: false });
  }

  /**
   * Submitting a typed name has three outcomes and the caller has to handle all of them: blocked on
   * an exact duplicate (§2.4), a fuzzy suggestion to consider (§3.2), or created.
   */
  async submitName(name: string, force = false): Promise<
    { kind: 'blocked'; suggestions: string[] } | { kind: 'suggestion'; candidate: Candidate } | { kind: 'created' }
  > {
    if (this.switchingFrom && this.busy) return { kind: 'blocked', suggestions: [] };
    return this.#write(async () => {
      const res = await api.name(this.billToken, name, force);
      if ('blocked' in res) return { kind: 'blocked' as const, suggestions: res.suggestions };
      if ('suggestion' in res) return { kind: 'suggestion' as const, candidate: res.suggestion };
      await this.#replaceIdentity(res.sessionToken, res.userId, capitalizeName(name.trim()), res.header);
      // candidates.length > 0 means she was shown the evidence list and typed a new name anyway
      // ("I'm none of these"); zero means there was never a placeholder to offer her.
      capture('web_identity_resolved', {
        outcome: 'created_new',
        source: this.candidates.length > 0 ? 'pick_name_declined' : 'name_entry_direct',
      });
      return { kind: 'created' as const };
    }, { kind: 'blocked' as const, suggestions: [] });
  }

  /** Releases this browser's binding, never the placeholder — her claims stay hers (E4). */
  async release(): Promise<void> {
    // Taps made as this person go to the server as this person, before the browser stops being them.
    await this.whenSaved();
    const groupName = this.header?.groupName ?? '';
    if (this.sessionToken) {
      try {
        await api.release(this.billToken, this.sessionToken);
      } catch {
        // Even if the server never hears it, this browser must stop being her — that is the whole
        // point of the button, and the stale session simply expires unused.
      }
    }
    clearSessionToken(this.billToken, groupName);
    this.sessionToken = null;
    this.identity = null;
    this.#serverBill = null;
    this.directSummary = false;
    this.claimEntry = null;
    this.changesOpen = false;
    this.editNotice = null;
    this.#changedUndo = [];
    this.#addedUnassigned.clear();
    this.#pending = {};
    this.#failed = {};
    // Someone else may pick a name next; never show them the last person's payments.
    ++this.#paymentsSeq;
    this.checkingPayments = false;
    this.myPayments = null;
    this.stopPolling();
    if (this.#onRelease) {
      this.#onRelease();
      return;
    }
    this.phase = 'loading';
    await this.resolve();
  }

  // ── claiming ─────────────────────────────────────────────────────────────────────────────

  /**
   * Who had each serving of a line: the app's servings sheet and "Who shared this?" chips (2026-12-10).
   * Rebuilds the whole line at once, so a guest may put anyone on any serving, as the app's phone holder can.
   */
  setServings(itemId: string, servings: string[][], expected?: ServingSnapshot): void {
    if (this.busy || this.lines.find(l => l.itemId === itemId)?.status === 'OVERCLAIMED') return;
    this.#failed = without(this.#failed, itemId);
    this.error = null;
    const line = this.lines.find(l => l.itemId === itemId);
    if (!line) return;
    if (!this.#inflight.has(itemId)) this.#expected.set(itemId, expected ?? servingSnapshot(line));
    this.#pending = { ...this.#pending, [itemId]: servings };
    if (servings.some((s) => s.includes(this.identity?.userId ?? ''))) {
      capture('claim_item_selected', { expense_id: this.bill?.expense.id, item_id: itemId });
    }
    if (!this.#inflight.has(itemId)) this.#inflight.set(itemId, this.#sendServings(itemId));
  }

  /** Sends a line's latest taps, one save at a time per line, until the server has the newest. */
  async #sendServings(itemId: string): Promise<void> {
    try {
      for (;;) {
        const sent = this.#pending[itemId];
        if (!sent) return;
        let bill: BillResponse;
        try {
          const res = await api.servings(this.billToken, this.sessionToken!, itemId, sent, this.#expected.get(itemId), false, this.expenseScope);
          if (!res.ok || res.stale) {
            this.#writeSeq++;
            this.#pending = without(this.#pending, itemId);
            if (res.bill) this.#applyBill(res.bill);
            else await this.refresh();
            this.error = "The servings changed. Check the latest picks and try again.";
            return;
          }
          if (!res.bill) throw new ApiError("NETWORK", 0);
          bill = res.bill;
        } catch (e) {
          // Put the line back as the server has it and say so; the guest can send it again.
          const latest = this.#pending[itemId] ?? sent;
          this.#writeSeq++;
          this.#pending = without(this.#pending, itemId);
          if (e instanceof ApiError && e.isTerminal) return this.#handle(e);
          const label = this.#serverBill?.items.find((i) => i.id === itemId)?.label ?? 'that line';
          const expected = this.#expected.get(itemId);
          const changed = latest.map((members, index) => JSON.stringify(members) !== JSON.stringify(expected?.slots[index] ?? []) ? index : -1).filter(index => index >= 0);
          const message = this.#addedUnassigned.has(itemId) && changed.length === 1
            ? `Serving ${changed[0] + 1} didn't save`
            : `"${label}" didn't save, so it's back how it was. Try again.`;
          this.#failed = { ...this.#failed, [itemId]: { itemId, servings: latest, message, expected } };
          void this.refresh();
          return;
        }
        this.#writeSeq++;
        // Both in one step, so the line never flashes back between the two.
        if (this.#pending[itemId] === sent) this.#pending = without(this.#pending, itemId);
        this.#applyBill(bill);
        const line = buildLines({ bill, myUserId: null, perItemByUser: {}, itemStatus: {} }).find(l => l.itemId === itemId);
        if (line) this.#expected.set(itemId, servingSnapshot(line));
      }
    } finally {
      this.#inflight.delete(itemId);
      this.#expected.delete(itemId);
    }
  }

  /** Sends the refused save again. */
  retrySave(): void {
    const failed = this.failedSave;
    if (!failed) return;
    const line = this.lines.find(l => l.itemId === failed.itemId);
    if (!line || JSON.stringify(servingSnapshot(line)) !== JSON.stringify(failed.expected)) {
      this.#failed = without(this.#failed, failed.itemId);
      this.error = "The servings changed. Check the latest picks and try again.";
      return;
    }
    this.setServings(failed.itemId, failed.servings, failed.expected);
  }

  /** Resolves once every tap so far has reached the server (or been refused). */
  async whenSaved(): Promise<void> {
    while (this.#inflight.size > 0) await Promise.all(this.#inflight.values());
  }

  get pickerPeople() {
    const people = new Map(this.peopleOnBill.map(p => [p.userId, p]));
    for (const p of this.bill?.groupMembers ?? []) {
      if (!people.has(p.userId)) people.set(p.userId, p);
    }
    return [...people.values()];
  }

  async addPerson(person: { userId: string } | { name: string }) {
    return this.#write(async () => {
      const result = await api.addBillPerson(this.billToken, this.sessionToken!, person, this.expenseScope);
      if (result.ok) {
        this.#writeSeq++;
        this.#applyBill(result.bill);
      }
      return result;
    }, null);
  }

  /**
   * Change a line. It applies, is attributed, and the payer is told; anyone can undo it (§2.7).
   *
   * The legacy ADD path retains its claimed-dish semantics for older callers. New UI uses addMissingLine.
   */
  async editLine(edit: {
    kind: EditKind;
    itemId?: string;
    label?: string;
    quantity?: number;
    unitPriceSubunits?: number;
  }): Promise<boolean> {
    return this.#write(async () => {
      if (edit.kind === 'ADD') {
        if (!this.bill || !this.identity) throw new ApiError('SESSION_REQUIRED', 401);
        const intent = billIntent('add', [
          this.bill.expense.id, this.identity.userId, edit.label, edit.quantity ?? 1, edit.unitPriceSubunits,
        ]);
        const res = await api.edit(this.billToken, this.sessionToken!, { ...edit, requestId: intent.id });
        if (!res.ok || !res.itemId) throw new ApiError('NETWORK', 0);
        intent.complete();
      } else {
        await api.edit(this.billToken, this.sessionToken!, edit);
      }
      await this.refresh();
      return true;
    }, false);
  }

  private readBill() {
    return api.bill(this.billToken, this.expenseScope && this.sessionToken ? { expenseId: this.expenseScope, sessionToken: this.sessionToken } : undefined);
  }

  async openEditorBill(token: string, sessionToken: string, identity: { userId: string; name: string }, expenseId?: string) {
    this.billToken = token;
    this.sessionToken = sessionToken;
    this.identity = identity;
    this.expenseScope = expenseId;
    this.phase = 'claiming';
    await this.refresh();
  }

  private moneyError(error: unknown) {
    if (error instanceof ApiError) {
      if (error.code === 'SESSION_REQUIRED') return 'SESSION_REQUIRED';
      if (error.code === 'CLAIMED_ELSEWHERE') return 'CLAIMED_ELSEWHERE';
      if (error.code === 'EXPIRED') return 'EXPIRED';
      if (error.code === 'GONE') return 'GONE';
      if (error.status >= 400 && error.status < 500) return 'REFUSED';
    }
    return 'NETWORK';
  }

  async saveBillEdit(edit: BillEditRequest): Promise<BillEditResult | { ok: false; reason: string }> {
    if (this.busy) return { ok: false, reason: 'BUSY' };
    if (!this.bill || !this.identity || !this.sessionToken) return { ok: false, reason: 'SESSION_REQUIRED' };
    this.busy = true;
    try {
      await this.whenSaved();
      if (this.failedSave) return { ok: false, reason: 'SERVINGS' };
      const intent = billIntent('bill-edit', [this.bill.expense.id, this.identity.userId, edit]);
      const answer = await api.editBillOnce(this.billToken, this.sessionToken, intent.id, edit, this.expenseScope);
      if (answer.ok && !answer.bill) throw new ApiError('NETWORK', 0);
      intent.complete();
      if (answer.bill) {
        this.#writeSeq++;
        this.#applyBill(answer.bill);
      }
      if (answer.ok) this.changesOpen = true;
      return answer;
    } catch (e) {
      return { ok: false, reason: this.moneyError(e) };
    } finally {
      this.busy = false;
    }
  }

  async addMissingLine(line: { label: string; quantity: number; unitSubunits: number }): Promise<{ ok: true; itemId: string } | { ok: false; reason: string }> {
    if (this.busy) return { ok: false, reason: 'BUSY' };
    if (!this.bill || !this.identity || !this.sessionToken) return { ok: false, reason: 'SESSION_REQUIRED' };
    this.busy = true;
    try {
      await this.whenSaved();
      if (this.failedSave) return { ok: false, reason: 'SERVINGS' };
      const intent = billIntent('add-line', [this.bill.expense.id, this.identity.userId, line]);
      const answer = await api.addLineOnce(this.billToken, this.sessionToken, intent.id, line, this.expenseScope);
      if (!answer.ok) {
        intent.complete();
        return { ok: false, reason: answer.reason ?? 'BACKEND' };
      }
      if (!answer.bill || !answer.itemId) throw new ApiError('NETWORK', 0);
      intent.complete();
      this.#writeSeq++;
      this.#applyBill(answer.bill);
      this.changesOpen = true;
      this.#addedUnassigned.add(answer.itemId);
      return { ok: true, itemId: answer.itemId };
    } catch (e) {
      return { ok: false, reason: this.moneyError(e) };
    } finally {
      this.busy = false;
    }
  }

  /** Re-identify the same guest without navigating away from their unsaved draft. */
  async pickEditNameAgain(): Promise<boolean> {
    if (!this.identity) return false;
    const userId = this.identity.userId;
    try {
      const result = this.expenseScope
        ? await inviteApi.claim(this.billToken, userId)
        : await api.claimPlaceholder(this.billToken, userId);
      if (!result.won || result.userId !== userId) return false;
      this.sessionToken = result.sessionToken;
      if (this.expenseScope) {
        if (this.header) saveInviteSession(this.billToken, this.header.groupName, result.sessionToken);
      } else if (this.header) saveSessionToken(this.billToken, this.header.groupName, result.sessionToken);
      this.editNotice = null;
      return true;
    } catch {
      return false;
    }
  }

  /** Take a change back. Anyone on the bill may, and a second undo of the same change does nothing. */
  async undoChange(editId: string): Promise<void> {
    if (this.busy || !this.writable || this.#changedUndo.includes(editId)) return;
    await this.#write(async () => {
      try {
        const result = await api.undo(this.billToken, this.sessionToken!, editId, undefined, this.expenseScope);
        if (!result.ok) {
          if (result.reason === 'CHANGED_SINCE') this.#changedUndo = [...this.#changedUndo, editId];
          else throw new ApiError('BACKEND', 400);
        }
        if (result.bill) {
          this.#writeSeq++;
          this.#applyBill(result.bill);
        } else await this.refresh();
      } catch (e) {
        if (!(e instanceof ApiError) || e.code !== 'CHANGED_SINCE') throw e;
        this.#changedUndo = [...this.#changedUndo, editId];
        await this.refresh();
      }
      capture('claim_undone', { expense_id: this.bill?.expense.id });
    }, undefined);
  }

  /**
   * "I paid for this" (§3.8, E24). The base is the `split_version` this page last read, and the server
   * decides against it: two guests both tapping this is E25, and the causally stale one is *told* who
   * the payer is rather than silently losing. That is not an error path, so it does not go through
   * `#handle` — it sets a notice and re-reads.
   */
  async setPayer(userId: string): Promise<boolean> {
    const base = this.bill?.expense.splitVersion;
    if (base === undefined) return false;
    return this.#write(async () => {
      const res = await api.setPayer(this.billToken, this.sessionToken!, userId, base);
      this.payerNotice = res.ok
        ? null
        : `${res.payerName ?? 'Someone else'} is the payer now. Nothing you claimed has changed.`;
      await this.refresh();
      return res.ok;
    }, false);
  }

  checkingPayments = $state(false);

  /** A missing share, a stale split or a zero without matching allocations proves nothing. */
  get verifiedRemaining(): number | null {
    const view = this.myPayments;
    if (!view || !Array.isArray(view.payments) || view.owedSubunits !== this.myTotalSubunits || view.owedSubunits <= 0) return null;
    const paid = view.payments.reduce((sum, p) => sum + p.hereSubunits, 0);
    const covered = view.coveredSubunits ?? 0;
    return Number.isSafeInteger(paid) && paid >= 0 && Math.max(view.owedSubunits - paid - covered, 0) === view.remainingSubunits
      ? view.remainingSubunits : null;
  }

  async loadPayerDetails(): Promise<void> {
    const session = this.sessionToken;
    if (!session) return;
    try {
      const details = await groupApi.view(this.billToken, session);
      if (this.sessionToken === session) this.details = details;
    } catch {
      if (this.sessionToken === session) this.details = null;
    }
  }

  async loadPayments(): Promise<void> {
    if (!this.sessionToken) return;
    const seq = ++this.#paymentsSeq;
    this.checkingPayments = true;
    try {
      const res = await api.payments(this.billToken, this.sessionToken);
      if (seq === this.#paymentsSeq) this.myPayments = res;
    } catch {
      if (seq === this.#paymentsSeq) this.myPayments = null;
    } finally {
      if (seq === this.#paymentsSeq) this.checkingPayments = false;
    }
  }

  /** Records "I paid". Returns what to tell the guest when it was refused, or null once saved. */
  async pay(amountSubunits: number, app: string | null): Promise<string | null> {
    const payer = this.bill?.payer.userId;
    const me = this.identity?.userId;
    const currency = this.currency;
    if (this.busy || !this.bill || !payer || !me || !this.sessionToken) return 'Check the bill and try again.';
    let intent: ReturnType<typeof billIntent>;
    try {
      intent = billIntent('payment', [this.bill.expense.id, me, payer, currency, amountSubunits, app]);
    } catch {
      return 'Allow site storage in this browser before recording a payment.';
    }
    return this.#paymentWrite(async () => {
      const result = await api.pay(this.billToken, this.sessionToken!, amountSubunits, app, intent.id, payer, currency);
      if (typeof result.ok !== 'boolean') throw new ApiError('NETWORK', 0);
      intent.complete();
      return result;
    });
  }

  /** Changes (or, with 0, removes) the guest's own payment. Same return as [pay]. */
  async changePayment(settlementId: string, amountSubunits: number): Promise<string | null> {
    return this.#paymentWrite(() => api.changePayment(this.billToken, this.sessionToken!, settlementId, amountSubunits));
  }

  async #paymentWrite(call: () => Promise<PaymentWriteResult>): Promise<string | null> {
    return this.#write(async () => {
      ++this.#paymentsSeq;
      const res = await call();
      ++this.#paymentsSeq;
      this.checkingPayments = false;
      this.myPayments = res;
      if (res.ok) return null;
      if (res.reason === 'ABOVE_CEILING' && res.ceilingSubunits !== null) {
        return `It can't be more than ${money(res.ceilingSubunits, this.currency)}, what you owe on this bill.`;
      }
      if (res.reason === 'LINKED') return 'This payment settled more than one bill, so it can only be removed whole.';
      if (res.reason === 'NOT_OWED') return "You don't owe anything on this bill.";
      return 'That payment changed. Check it and try again.';
    }, "Couldn't save that. Check your connection and try again.");
  }

  /**
   * A nudge-silencer, not a lock: the guest can come back and change anything (§3.3, E31).
   *
   * In a group it ends on the group's Balances, never on this bill's summary: "You owe Ian $10, Pay Ian" is
   * wrong when Ian owes the guest $50 overall (owner, 2026-12-27). A one-time split has no other balance.
   */
  async setDone(done: boolean): Promise<void> {
    await this.#write(async () => {
      // "I'm done" is a statement about what is claimed, so the taps it covers land first.
      await this.whenSaved();
      if (done && this.failedSave) return;
      await api.done(this.billToken, this.sessionToken!, done);
      if (done) {
        const me = this.identity?.userId;
        const itemCount = me ? this.bill?.claims.filter((c) => c.user_id === me && c.quantity > 0).length ?? 0 : 0;
        capture('claim_submitted', { expense_id: this.bill?.expense.id, item_count: itemCount });
      }
      if (done && this.bill) {
        const picks: FinishedPicks = {
          title: this.bill.expense.title,
          shareSubunits: this.myTotalSubunits,
          currency: this.currency,
          payerUserId: this.bill.payer.userId ?? null,
        };
        if (this.#onDone) {
          await this.#onDone(picks);
          return;
        }
        if (this.header?.kind === 'group') {
          this.#openedFromGroup = false;
          if (this.#toGroupPage(picks)) return;
        }
      }
      await this.refresh();
      this.phase = done ? 'summary' : 'claiming';
    }, undefined);
  }

  // ── internals ────────────────────────────────────────────────────────────────────────────

  #adopt(sessionToken: string, userId: string, name: string, header: BillHeader): void {
    this.sessionToken = sessionToken;
    this.identity = { userId, name };
    this.header = header;
    saveSessionToken(this.billToken, header.groupName, sessionToken);
  }

  /** One place where every write reports failure, so no screen can quietly swallow one. */
  async #write<T>(run: () => Promise<T>, fallback: T): Promise<T> {
    this.busy = true;
    this.error = null;
    try {
      return await run();
    } catch (e) {
      this.#handle(e);
      return fallback;
    } finally {
      this.busy = false;
    }
  }

  #handle(e: unknown): void {
    if (e instanceof ApiError && e.isTerminal && this.editingMoney) {
      this.editNotice = e.code === 'EXPIRED' ? 'This bill link has expired.' : 'This bill link no longer works.';
      this.stopPolling();
      return;
    }
    if (e instanceof ApiError && e.isTerminal) {
      // A terminal or temporary link refusal stops writes; keep the amount and payment option visible.
      this.stopPolling();
      this.phase = e.code === 'EXPIRED' ? 'expired' : 'gone';
      return;
    }
    this.error =
      e instanceof ApiError && e.code === 'NETWORK'
        ? "That didn't send. Check your connection and try again."
        : "That didn't save. Try again.";
  }
}

export const store = new ClaimStore();

function without<T>(record: Record<string, T>, key: string): Record<string, T> {
  const { [key]: _, ...rest } = record;
  return rest;
}
