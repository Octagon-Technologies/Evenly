<script lang="ts">
  /**
   * `ExpenseDetailScreen` (ui/screen/expense/ExpenseDetailScreen.kt) for a guest: a pushed screen with
   * the hero card (amount, "total expense", your status, who paid, Edit), the split list and the change
   * log. One expense, opened from the group page: who paid, who owes what, its change log with Undo, and
   * Edit. An itemized bill is changed line by line on its own claim page, so it links there instead.
   *
   * Edits apply at once and anyone in the group may undo them, the same rule as a bill line
   * (web/AGENTS.md): there is no approval queue to wait on.
   */
  import { untrack, type Snippet } from 'svelte';
  import IdentityBar from '../../components/IdentityBar.svelte';
  import Screen from '../../components/Screen.svelte';
  import Avatar from '../../components/Avatar.svelte';
  import Icon from '../../components/Icon.svelte';
  import { money, shortDate } from '../../lib/format.ts';
  import { category } from '../../lib/category.ts';
  import type { GroupStore } from '../../lib/group.svelte.ts';
  import type { GroupExpense, GroupPayment } from '../../lib/api.ts';
  import type { Debt } from '../../lib/money/balances.ts';
  import ExpenseForm from './ExpenseForm.svelte';
  import EditBill from '../EditBill.svelte';
  import ServingsSheet from '../ServingsSheet.svelte';
  import BillChanges from '../../components/BillChanges.svelte';
  import { mergeBillChanges } from '../../lib/billChanges.ts';
  import { ClaimStore } from '../../lib/store.svelte.ts';
  import SettleSheet from './SettleSheet.svelte';
  import ImageViewer from '../../components/ImageViewer.svelte';
  import { saveInviteSession } from '../../lib/session.ts';
  import { chooseProof } from '../../lib/proofAudience.ts';
  import { toProofFile, ProofImageError } from '../../lib/proofImage.ts';

  interface Props {
    store: GroupStore;
    expense: GroupExpense;
    onclose: () => void;
    onsaved: (message: string) => void;
    /** The bill is the whole page (a one-time bill's `/s/` link): no back button, and [footer] at the end. */
    standalone?: boolean;
    footer?: Snippet;
    /** Under the hero card, like the app's one-time bill "Share the link". */
    afterHero?: Snippet;
    /** The top bar's trailing slot: a one-time bill's "Viewing as" pill. */
    topAction?: Snippet;
    onchange?: () => void;
    /** Opened from this bill's own claim page: "Change your items" goes back there instead of linking. */
    onitems?: () => void;
    /** Opens this bill's claim page over the group page. The link stays a real one for a new tab. */
    onpick?: (event: MouseEvent, billToken: string) => void;
  }

  const { store, expense, onclose, onsaved, standalone = false, footer, afterHero, topAction, onchange, onitems, onpick }: Props = $props();

  let editing = $state(false);
  let paying = $state(false);
  /** Set when the guest paid this bill and is recording what one person paid them back. */
  let receiving = $state<Debt | null>(null);
  // What the guest still owes on this one bill, as a debt to its payer: the per-expense pay-back path.
  const owe = $derived.by(() => {
    const stake = store.stake(expense);
    if (!stake || stake.owedToMe || !expense.payerUserId) return null;
    return { debtorUserId: store.me, creditorUserId: expense.payerUserId, currency: expense.currency, amountSubunits: stake.subunits };
  });
  let problem = $state<string | null>(null);

  // Receipts, payment screenshots, and the payments on this bill: the same things the app's
  // bill screen shows, so a guest can check a payment without asking (docs/features/payment-proof.md).
  const paymentsHere = $derived(store.paymentsOn(expense.id));
  const receipts = $derived((expense.receipts ?? []).filter((r) => r.url && !r.mimeType.includes('pdf')));
  const pdfReceipts = $derived((expense.receipts ?? []).filter((r) => r.url && r.mimeType.includes('pdf')));
  const proofs = $derived(paymentsHere.filter((x) => x.payment.proof?.url));
  let viewing = $state<{ url: string; title: string; caption?: string; detail?: string; payment?: GroupPayment } | null>(null);
  let fileInput = $state<HTMLInputElement | null>(null);
  let proofFor = $state<GroupPayment | null>(null);

  const APPS: Record<string, string> = { VENMO: 'Venmo', CASH_APP: 'Cash App', PAYPAL: 'PayPal', ZELLE: 'Zelle', MPESA: 'M-Pesa', CASH: 'Cash', BANK: 'Bank transfer', OTHER: 'Other' };
  function appLabel(app: string | null): string | null {
    return app ? (APPS[app] ?? app) : null;
  }

  function paymentTitle(p: GroupPayment): string {
    if (p.fromUserId === store.me) return `You paid ${store.name(p.toUserId)}`;
    if (p.toUserId === store.me) return `${store.name(p.fromUserId)} paid you`;
    return `${store.name(p.fromUserId)} paid ${store.name(p.toUserId)}`;
  }

  function day(ms: number): string {
    return new Date(ms).toLocaleDateString([], { day: 'numeric', month: 'short' });
  }

  function openProof(p: GroupPayment) {
    if (!p.proof?.url) return;
    viewing = {
      url: p.proof.url,
      title: 'Payment screenshot',
      // A netted row's amount is cash plus what cancelled out, so it would not match the screenshot.
      caption: [p.linkId ? paymentTitle(p) : `${paymentTitle(p)} ${money(p.amountSubunits, p.currency)}`, appLabel(p.paymentApp)].filter(Boolean).join(' · '),
      detail: `${day(p.settledAt)} · added by ${p.proof.uploadedBy === store.me ? 'you' : store.name(p.proof.uploadedBy)}`,
      payment: p,
    };
  }

  function addProof(p: GroupPayment) {
    chooseProof(() => {
      proofFor = p;
      fileInput?.click();
    });
  }

  async function onProofPicked(file: File | undefined) {
    const p = proofFor;
    proofFor = null;
    if (!file || !p) return;
    try {
      problem = await store.setProof(p.id, await toProofFile(file));
      if (!problem) onsaved('Screenshot added');
    } catch (e) {
      problem = e instanceof ProofImageError ? e.message : "That image couldn't be read. Try another one.";
    }
  }

  async function removeProof(p: GroupPayment) {
    viewing = null;
    problem = await store.setProof(p.id, null);
    if (!problem) onsaved('Screenshot removed');
  }

  // Only the payer records money coming back in, and only from someone who still owes on this bill.
  const canReceive = $derived(!store.view?.readOnly && expense.payerUserId === store.me);
  function receiveFrom(userId: string, remainingSubunits: number) {
    receiving = { debtorUserId: userId, creditorUserId: store.me, currency: expense.currency, amountSubunits: remainingSubunits };
  }

  const editable = $derived(!store.view?.readOnly && ['EVEN', 'EXACT', 'PERCENT', 'ITEMIZED'].includes(expense.splitMode));
  const edits = $derived(store.editsFor(expense.id));
  const token = $derived(store.billToken(expense));

  const claim = new ClaimStore();
  let loadingBill = $state(false);
  let repairId = $state<string | null>(null);
  let historyOpen = $state(false);
  let refused = $state<string[]>([]);
  const itemized = $derived(expense.splitMode === 'ITEMIZED');
  const history = $derived(mergeBillChanges(claim.bill, edits, Object.fromEntries((store.view?.members ?? []).map(m => [m.userId, m.name])), expense.currency, itemized));

  let readPending: Promise<void> | null = null;
  async function readItemized() {
    if (readPending) return readPending;
    if (!store.view) return;
    loadingBill = true;
    // Existing bill links use the ordinary bill scope. Other group members use group-session + expenseId.
    const billToken = token ?? (standalone || onitems ? store.token : null);
    claim.header = {
      groupName: store.view.header.groupName, title: expense.title, currency: expense.currency,
      totalSubunits: expense.amountSubunits, itemCount: expense.lineCount, claimedCount: 0,
      participantCount: expense.participantIds.length,
    };
    claim.details = store.view;
    readPending = claim.openEditorBill(billToken ?? store.token, store.sessionToken, store.view.me, billToken ? undefined : expense.id);
    try { await readPending; }
    finally { readPending = null; loadingBill = false; }
  }

  $effect(() => {
    if (itemized && store.view) {
      const version = store.view.version;
      untrack(() => {
        if (!claim.bill) void readItemized();
        else if (version !== claim.bill.version && !editing) void claim.refresh();
      });
    }
  });

  async function openEdit() {
    if (!itemized) { editing = true; return; }
    if (!claim.bill) await readItemized();
    if (!claim.bill) { problem = "Couldn't open the bill. Try again."; return; }
    editing = true;
  }

  function adoptEditorSession() {
    if (!claim.sessionToken || claim.sessionToken === store.sessionToken || claim.identity?.userId !== store.me) return;
    store.sessionToken = claim.sessionToken;
    if (!standalone && !onitems && store.view) saveInviteSession(store.token, store.view.header.groupName, claim.sessionToken);
  }

  async function savedItemized() {
    adoptEditorSession();
    editing = false;
    historyOpen = true;
    repairId = claim.lines.find(l => l.status === 'OVERCLAIMED')?.itemId ?? null;
    onsaved('Changes saved');
    await store.load();
  }

  async function undo(editId: string) {
    if (itemized) {
      await claim.undoChange(editId);
      problem = claim.error;
      await store.load();
    } else {
      problem = await store.undo(editId);
      if (problem?.includes('changed')) refused = [...refused, editId];
    }
    if (!problem) onsaved('Change undone');
  }
</script>

{#if paying && owe}
  <SettleSheet
    {store}
    forExpense={{ id: expense.id, title: expense.title, debt: owe }}
    onclose={() => (paying = false)}
    ondone={(m) => {
      paying = false;
      onsaved(m);
    }}
  />
{:else if receiving}
  <SettleSheet
    {store}
    forExpense={{ id: expense.id, title: expense.title, debt: receiving }}
    onclose={() => (receiving = null)}
    ondone={(m) => {
      receiving = null;
      onsaved(m);
    }}
  />
{:else if editing && itemized && claim.bill}
  <EditBill store={claim} onclose={() => { adoptEditorSession(); editing = false; }} onsaved={savedItemized} />
{:else if editing}
  <ExpenseForm
    {store}
    {expense}
    onclose={() => (editing = false)}
    onsaved={(m) => {
      editing = false;
      onsaved(m);
    }}
  />
{:else}
  {@const stake = store.stake(expense)}
  {@const iPaid = expense.payerUserId === store.me}
  {@const payerName = iPaid ? (store.view?.me.name ?? 'You') : store.name(expense.payerUserId)}
  {@const cat = category(expense.categoryId)}
  <Screen title={expense.title} onback={onclose} nav={standalone ? 'none' : 'back'} action={topAction}>
    {#snippet header()}
      {#if onchange}<IdentityBar name={store.view?.me.name} onhome={onclose} {onchange} />{/if}
    {/snippet}
    <div class="evcard evcard--pad">
      <div class="hero-top">
        <div>
          <div class="mono hero-amt">{money(expense.amountSubunits, expense.currency)}</div>
          <div class="hero-k">total expense</div>
        </div>
        {#if expense.categoryId}
          <span class="tag tag--blue tag--lg" style="color:{cat.color}"><Icon name={cat.icon} size={16} /></span>
        {/if}
      </div>
      <!-- PersonalStatusBand: where the guest stands on this one bill. -->
      {#if stake}
        <div class="band" class:band--owed={stake.owedToMe}>
          {stake.owedToMe ? "You're owed" : 'You owe'}
          <b class="mono">{money(stake.subunits, expense.currency)}</b>
          {stake.owedToMe ? 'on this bill' : `to ${store.name(expense.payerUserId)}`}
        </div>
      {:else if store.settled(expense)}
        <div class="band band--owed"><Icon name="check" size={16} />All paid up</div>
      {/if}
      <div class="divider"></div>
      <div class="payer">
        <Avatar name={payerName} me={iPaid} size="sm" />
        <span class="grow"><b>{iPaid ? 'You' : payerName}</b>{iPaid ? ' paid this' : ' paid'}</span>
        <span class="payer-d">{shortDate(expense.date)}</span>
      </div>
      {#if editable}
        <button type="button" class="btn" style="margin-top:14px" aria-busy={loadingBill} onclick={openEdit}>
          <Icon name="edit" size={18} />Edit expense
        </button>
      {/if}
    </div>
    {#if afterHero}{@render afterHero()}{/if}

    {#if expense.splitMode === 'ITEMIZED'}
      {#if onitems}
        <button type="button" class="btn btn--tonal" style="margin-top:12px" onclick={onitems}>
          <Icon name="receipt" size={18} />{expense.iClaimed ? 'Change your items' : 'Pick your items'}
        </button>
      {:else if token}
        <a class="btn btn--tonal" style="margin-top:12px;text-decoration:none" href={`/b/${token}?from=group`} onclick={(e) => onpick?.(e, token)}>
          <Icon name="receipt" size={18} />{expense.iClaimed ? 'Change your items' : 'Pick your items'}
        </a>
      {:else}
        <p class="sub" style="margin-top:12px">Split by items. You weren't listed on it, so there's nothing for you to pick.</p>
      {/if}
    {/if}

    {#if expense.shares.length > 0}
      <div class="sec" style="margin-top:20px">{expense.splitMode === 'ITEMIZED' ? 'Split by items' : 'Split'}</div>
      <div class="evcard">
        {#each expense.shares as s (s.userId)}
          {@const me = s.userId === store.me}
          {@const isPayer = s.userId === expense.payerUserId}
          {@const name = me ? (store.view?.me.name ?? 'You') : store.name(s.userId)}
          {@const paid = Math.max(0, s.owedSubunits - s.remainingSubunits)}
          {@const paidPart = s.owedSubunits > 0 ? Math.min(1, paid / s.owedSubunits) : 0}
          {@const cleared = s.remainingSubunits <= 0}
          {@const canPay = me && !!owe && !store.view?.readOnly}
          {@const canGet = !me && canReceive && !cleared}
          <!-- ExpenseDetailScreen's split row: a 4px blue rail marks yours, the balance chip records a payment. -->
          <div class="srow hair" class:srow--me={me}>
            <Avatar {name} {me} size="sm" />
            {#if isPayer}
              <div class="grow">
                <div class="sname"><b>{me ? 'You' : name}</b></div>
                <div class="sk">Paid the bill</div>
              </div>
              <div class="sv">
                <span class="mono">{money(s.owedSubunits, expense.currency)}</span>
                <span class="sk">share</span>
              </div>
            {:else}
              <div class="grow">
                <div class="stop">
                  <b class="sname grow">{me ? 'You' : name}</b>
                  {#if canPay || canGet}
                    <button
                      type="button"
                      class="bchip"
                      class:bchip--paid={cleared}
                      aria-label={me ? 'Record your payment' : `Record a payment from ${name}`}
                      onclick={() => (me ? (paying = true) : receiveFrom(s.userId, s.remainingSubunits))}
                    >
                      <span class:mono={!cleared}>{cleared ? '✓ Paid' : `${money(s.remainingSubunits, expense.currency)} left`}</span>
                      <Icon name="chevR" size={14} />
                    </button>
                  {:else}
                    <span class="mono sbal" class:sbal--paid={cleared}>
                      {cleared ? 'settled' : `${money(s.remainingSubunits, expense.currency)} left`}
                    </span>
                  {/if}
                </div>
                <div class="prog-s" class:prog-s--paid={cleared}><i style="width:{(cleared ? 1 : paidPart) * 100}%"></i></div>
                <div class="sk mono">Paid {money(paid, expense.currency)} of {money(s.owedSubunits, expense.currency)}</div>
                {#if (s.coveredSubunits ?? 0) > 0}
                  <div class="sk">{money(s.coveredSubunits ?? 0, expense.currency)} came from extra {me ? 'you' : name} paid before</div>
                {/if}
              </div>
            {/if}
          </div>
        {/each}
      </div>
    {/if}

    {#if owe && !store.view?.readOnly}
      <button type="button" class="btn" style="margin-top:16px" onclick={() => (paying = true)}>
        Pay {store.name(owe.creditorUserId)} back
      </button>
    {/if}

    {#if receipts.length > 0 || pdfReceipts.length > 0 || proofs.length > 0}
      <!-- The app's "Receipt" card: thumbnails in a row, payment screenshots after a rule. -->
      <div class="evcard evcard--pad" style="margin-top:16px">
        <div class="cardt">
          {receipts.length + pdfReceipts.length > 0 && proofs.length > 0 ? 'Receipt & payments' : proofs.length > 0 ? 'Payment screenshots' : 'Receipt'}
        </div>
        <div class="strip">
          {#each receipts as r (r.id)}
            <button type="button" class="shot" onclick={() => (viewing = { url: r.url!, title: 'Receipt' })}>
              <img src={r.url} alt="Receipt" />
              <span>Receipt</span>
            </button>
          {/each}
          {#each pdfReceipts as r (r.id)}
            <a class="shot shot--file" href={r.url} target="_blank" rel="noopener noreferrer"><b>PDF</b><span>Receipt</span></a>
          {/each}
          {#if receipts.length + pdfReceipts.length > 0 && proofs.length > 0}<span class="strip__rule" aria-hidden="true"></span>{/if}
          {#each proofs as x (x.payment.id)}
            <button type="button" class="shot" onclick={() => openProof(x.payment)}>
              <img src={x.payment.proof!.url} alt="Payment screenshot" />
              <span>{store.name(x.payment.fromUserId)} · {money(x.here, expense.currency)}</span>
            </button>
          {/each}
        </div>
      </div>
    {/if}

    {#if paymentsHere.length > 0}
      <div class="sec" style="margin-top:20px">Payments</div>
      <div class="evcard">
        {#each paymentsHere as x (x.payment.id)}
          {@const p = x.payment}
          <div class="prow hair">
            {#if p.proof?.url}
              <button type="button" class="pthumb" aria-label="See the payment screenshot" onclick={() => openProof(p)}>
                <img src={p.proof.url} alt="" />
              </button>
            {:else if store.inPayment(p)}
              <button type="button" class="pthumb pthumb--add" aria-label="Add a screenshot" disabled={store.busy} onclick={() => addProof(p)}>
                <Icon name="plus" size={16} />
              </button>
            {/if}
            <span class="grow">
              <span class="pt">{paymentTitle(p)}</span>
              <span class="sk" style="display:block">
                {[appLabel(p.paymentApp), day(p.settledAt), p.linkId ? 'settled together' : null, !p.proof?.url && store.inPayment(p) ? 'No screenshot' : null].filter(Boolean).join(' · ')}
              </span>
            </span>
            <span class="mono pa">{money(x.here, expense.currency)}</span>
          </div>
        {/each}
      </div>
    {/if}

    <BillChanges rows={history} open={historyOpen} ontoggle={() => historyOpen = !historyOpen}
      onundo={undo} writable={!store.view?.readOnly} refused={[...refused, ...claim.refusedUndoIds]} />

    {#if problem}<div class="note note--amber" role="alert" style="margin-top:12px">{problem}</div>{/if}
    <input
      bind:this={fileInput}
      type="file"
      accept="image/*"
      hidden
      onchange={(e) => {
        void onProofPicked((e.currentTarget as HTMLInputElement).files?.[0]);
        (e.currentTarget as HTMLInputElement).value = '';
      }}
    />
    {#if footer}{@render footer()}{/if}
  </Screen>
  {#if repairId}
    <ServingsSheet store={claim} itemId={repairId} onclose={() => { repairId = null; void store.load(); }} />
  {/if}
  {#if viewing}
    {@const v = viewing}
    <ImageViewer
      url={v.url}
      title={v.title}
      caption={v.caption ?? null}
      detail={v.detail ?? null}
      onclose={() => (viewing = null)}
      onremove={v.payment && v.payment.proof?.uploadedBy === store.me && !store.view?.readOnly ? () => removeProof(v.payment!) : null}
    />
  {/if}
{/if}

<style>
  .cardt {
    font-size: 17px;
    font-weight: 600;
  }
  .strip {
    display: flex;
    gap: 12px;
    overflow-x: auto;
    padding-top: 10px;
    align-items: flex-start;
  }
  .strip__rule {
    width: 1px;
    align-self: stretch;
    background: var(--border);
    flex: none;
  }
  .shot {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 5px;
    background: none;
    border: 0;
    padding: 0;
    font: inherit;
    font-size: 15px;
    color: var(--ink-2);
    cursor: pointer;
    flex: none;
    text-decoration: none;
  }
  .shot img,
  .shot--file b {
    width: 72px;
    height: 92px;
    object-fit: cover;
    border-radius: 10px;
    border: 1px solid var(--border);
    background: var(--surface);
  }
  .shot--file b {
    display: grid;
    place-items: center;
    color: var(--ink-3);
  }
  .prow {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 16px;
  }
  .pt {
    display: block;
    font-size: 17px;
    font-weight: 600;
  }
  .pa {
    font-size: 17px;
    font-weight: 600;
  }
  .pthumb {
    width: 32px;
    height: 42px;
    border-radius: 7px;
    border: 1px solid var(--border);
    padding: 0;
    overflow: hidden;
    background: var(--surface);
    cursor: pointer;
    flex: none;
    display: grid;
    place-items: center;
  }
  .pthumb img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .pthumb--add {
    border: 1.3px dashed var(--blue);
    color: var(--blue);
    background: none;
  }
  .hero-top {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
  }
  /* EvenlyTheme.amounts.hero: 40px mono semibold. */
  .hero-amt {
    font-size: 40px;
    font-weight: 600;
    letter-spacing: -1px;
    line-height: 1.1;
  }
  .hero-k {
    font-size: 15px;
    color: var(--ink-2);
    margin-top: 2px;
  }
  .tag--lg {
    height: 34px;
    padding: 0 10px;
  }
  .band {
    display: flex;
    align-items: center;
    gap: 6px;
    margin-top: 14px;
    padding: 10px 12px;
    border-radius: 12px;
    background: var(--blue-tint);
    color: var(--blue);
    font-size: 17px;
  }
  .band b {
    font-weight: 600;
  }
  .band--owed {
    background: var(--green-tint);
    color: var(--green);
  }
  .divider {
    height: 1px;
    background: var(--border);
    margin: 14px 0;
  }
  .payer {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 17px;
  }
  .payer-d {
    font-size: 15px;
    color: var(--ink-2);
  }
  .srow {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 14px 16px;
  }
  /* Yours is marked by the rail alone, like the app: a full-row tint hid the blue chip on it. */
  .srow--me {
    box-shadow: inset 4px 0 0 var(--blue);
  }
  .srow:has(.stop) {
    align-items: flex-start;
  }
  .stop {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  /* BalanceChip: pill, blue tint, mono label and a chevron; green "✓ Paid" once settled. */
  .bchip {
    display: inline-flex;
    align-items: center;
    gap: 2px;
    min-height: 32px;
    padding: 4px 6px 4px 10px;
    border: 0;
    border-radius: 99px;
    background: var(--blue-tint);
    color: var(--blue);
    font: inherit;
    font-size: 17px;
    font-weight: 600;
    cursor: pointer;
    flex: none;
  }
  .bchip--paid {
    background: var(--green-tint);
    color: var(--green);
  }
  .sbal {
    font-size: 17px;
    font-weight: 600;
  }
  .sbal--paid {
    color: var(--green);
  }
  .prog-s--paid {
    background: var(--green-tint);
  }
  .prog-s--paid i {
    background: var(--green);
  }
  .sname {
    font-size: 17px;
  }
  .sname b {
    font-weight: 600;
  }
  .sk {
    font-size: 15px;
    color: var(--ink-2);
    margin-top: 2px;
  }
  .prog-s {
    height: 4px;
    border-radius: 2px;
    background: var(--blue-tint-2);
    margin-top: 6px;
    overflow: hidden;
  }
  .prog-s i {
    display: block;
    height: 100%;
    background: var(--blue);
  }
  .sv {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    font-size: 17px;
    font-weight: 600;
  }
</style>
