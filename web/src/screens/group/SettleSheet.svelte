<script lang="ts">
  /**
   * "Settle up" from the group page: pick who, confirm how much, record it. The money moves however the
   * two of them usually pay; this only records it. The amount is the difference between the two of them:
   * the smaller side cancels, then the rest comes off oldest bill first (`record_web_net_payment_once`). The person paid gets a push and can remove it from the app.
   *
   * Opened with a debt owed TO the guest, it records the other direction: "Bob paid me $20" against one
   * bill the guest paid for. Any amount up to what is left is fine, so a partial payment is just a number.
   *
   * "All of it" / "Part of it" under the amount, as `PaySheet` and the app's `EvPayAmountPicker` (owner,
   * 2026-12-18): a pre-filled field alone didn't read as editable. "Part of it" focuses the field with the
   * amount selected; typing anything but the full amount flips to it.
   */
  import { tick, untrack } from 'svelte';
  import Sheet from '../../components/Sheet.svelte';
  import Avatar from '../../components/Avatar.svelte';
  import { amount, money, parseAmount, symbol } from '../../lib/format.ts';
  import type { GroupStore } from '../../lib/group.svelte.ts';
  import type { Debt, NetDebt } from '../../lib/money/balances.ts';
  import type { ProofFile } from '../../lib/api.ts';
  import ProofPicker from '../../components/ProofPicker.svelte';

  interface Props {
    store: GroupStore;
    onclose: () => void;
    ondone: (message: string) => void;
    /** One expense instead of the whole balance: the debt is that bill's remainder, either direction. */
    forExpense?: { id: string; title: string; debt: Debt };
    /** One person's whole balance, from their card on the Balances tab. Either direction. */
    forDebt?: NetDebt;
  }

  const { store, onclose, ondone, forExpense, forDebt }: Props = $props();

  const debts = $derived(forExpense ? [forExpense.debt] : forDebt ? [forDebt] : store.debts.iOwe);
  // Seeded once when the sheet opens: with one person owed, they are already picked.
  const first = untrack(() =>
    forExpense
      ? forExpense.debt
      : forDebt
        ? forDebt
        : store.debts.iOwe.length === 1
          ? store.debts.iOwe[0]
          : null,
  );
  let picked = $state<Debt | NetDebt | null>(first);
  let text = $state(first ? amount(first.amountSubunits, first.currency) : '');
  let problem = $state<string | null>(null);
  let saving = $state(false);
  let proof = $state<ProofFile | null>(null);
  let part = $state(false);
  let input = $state<HTMLInputElement | null>(null);
  const typed = $derived(picked ? parseAmount(text, picked.currency) : null);
  // "They paid me": the guest is the one owed, so the other person is the debtor.
  const received = $derived(!!picked && picked.creditorUserId === store.me);
  const cancelled = $derived(picked && 'cancelledSubunits' in picked ? picked.cancelledSubunits : 0);
  const other = $derived(picked ? store.name(received ? picked.debtorUserId : picked.creditorUserId) : '');

  function pick(d: Debt | NetDebt) {
    picked = d;
    text = amount(d.amountSubunits, d.currency);
    part = false;
    problem = null;
  }

  function onInput() {
    part = !!picked && typed !== picked.amountSubunits;
    problem = null;
  }

  function all() {
    if (!picked) return;
    part = false;
    text = amount(picked.amountSubunits, picked.currency);
    problem = null;
  }

  async function partOf() {
    part = true;
    problem = null;
    await tick();
    input?.focus();
    input?.select();
  }

  async function save() {
    if (saving || store.busy) return;
    if (!picked) {
      problem = 'Pick who you paid.';
      return;
    }
    const subunits = parseAmount(text, picked.currency);
    if (subunits === null || subunits <= 0) {
      problem = received ? `Enter what ${other} paid you.` : 'Enter what you paid.';
      return;
    }
    if (subunits > picked.amountSubunits) {
      problem = received
        ? `That's more than ${other} owes you here (${money(picked.amountSubunits, picked.currency)}).`
        : `That's more than you owe ${other} (${money(picked.amountSubunits, picked.currency)}).`;
      return;
    }
    const expenseId = forExpense?.id ?? null;
    const debt = picked;
    const requestId = store.paymentRequestId(debt, subunits, expenseId);
    saving = true;
    problem = null;
    try {
      const res = await store.pay(debt, subunits, expenseId, requestId);
      if (!res.settlementId) {
        problem = res.problem ?? 'Could not confirm the payment. Try again.';
        return;
      }
      // The payment is recorded either way, so the sheet closes. A screenshot that didn't upload can be
      // added from the expense's Payments list, which is where the toast points.
      const proofFailed = !!proof && !!(await store.setProof(res.settlementId, proof));
      ondone(proofFailed ? "Payment recorded. The screenshot didn't upload, so add it from the expense." : 'Payment recorded');
    } finally {
      saving = false;
    }
  }
</script>

<!-- SettleSingleSheet (ui/screen/settle/SettleSingleSheet.kt): Lg avatar, "Pay X", Amount, the action. -->
<Sheet title={received ? 'Record a payment' : 'Settle up'} onclose={() => { if (!saving) onclose(); }}>
  {#if picked}
    <div class="who">
      <Avatar name={other} size="lg" />
      <div class="who-t">{received ? `${other} paid you` : `Pay ${other}`}</div>
      <div class="who-s">
        {#if received}
          <b class="mono">{money(picked.amountSubunits, picked.currency)}</b> left{forExpense ? ` on ${forExpense.title}` : ''}
        {:else}
          You owe <b class="mono">{money(picked.amountSubunits, picked.currency)}</b>{forExpense ? ` for ${forExpense.title}` : ''}
        {/if}
      </div>
      {#if cancelled > 0}
        <div class="who-s">
          {money(picked.amountSubunits + cancelled, picked.currency)} minus the {money(cancelled, picked.currency)}
          {received ? 'you owe' : `${other} owes you`}
        </div>
      {/if}
    </div>
  {/if}
  {#if debts.length > 1}
    <span class="flbl">Who did you pay?</span>
    <div class="chips" style="margin:0 0 16px">
      {#each debts as d (d.creditorUserId + d.currency)}
        <button type="button" class="chip chip--pick" class:chip--picked={picked === d} disabled={saving} onclick={() => pick(d)}>
          <Avatar name={store.name(d.creditorUserId)} />{store.name(d.creditorUserId)}
        </button>
      {/each}
    </div>
  {/if}
  {#if picked}
    <label class="flbl" for="settle-amount">Amount</label>
    <div class="amtin">
      <span class="mono amtin-s">{symbol(picked.currency)}</span>
      <input
        id="settle-amount"
        class="mono"
        type="text"
        inputmode="decimal"
        placeholder="0.00"
        aria-label={received ? `What ${other} paid you` : 'What you paid'}
        disabled={saving}
        bind:this={input}
        bind:value={text}
        oninput={onInput}
      />
    </div>
    <div class="seg settle-seg" role="tablist">
      <button type="button" role="tab" aria-selected={!part} disabled={saving} onclick={all}>All of it</button>
      <button type="button" role="tab" aria-selected={part} disabled={saving} onclick={partOf}>Part of it</button>
    </div>
    {#if part}
      <p class="helper">
        {#if typed !== null && typed > 0 && typed < picked.amountSubunits}
          {money(picked.amountSubunits - typed, picked.currency)} left after this.
        {:else}
          {received ? `Up to the ${money(picked.amountSubunits, picked.currency)} left.` : `Enter what you paid, up to ${money(picked.amountSubunits, picked.currency)}.`}
        {/if}
      </p>
    {/if}
  {/if}
  {#if picked}
    <ProofPicker otherName={other} value={proof} onchange={(f) => (proof = f)} />
  {/if}
  {#if problem}<div class="note note--alert" role="alert">{problem}</div>{/if}
  <button type="button" class="btn" aria-busy={saving} onclick={save}>
    {picked ? (received ? `${other} paid me` : `I paid ${other}`) : 'Record payment'}
  </button>
</Sheet>

<style>
  .who {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 10px;
    margin-bottom: 16px;
    text-align: center;
  }
  .who-t {
    font-size: 20px;
    font-weight: 600;
  }
  .who-s {
    font-size: 15px;
    color: var(--ink-2);
    margin-top: -8px;
  }
  .who-s b {
    color: var(--ink);
    font-weight: 600;
  }
  /* EvAmountInput: 60px, 12px corners, symbol prefix, mono semibold. */
  .amtin {
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 60px;
    padding: 0 14px;
    border: 1px solid var(--border-strong);
    border-radius: 12px;
  }
  .amtin:focus-within {
    border-color: var(--blue);
    box-shadow: inset 0 0 0 1px var(--blue);
  }
  .amtin-s {
    font-size: 24px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .amtin input {
    flex: 1;
    min-width: 0;
    border: none;
    outline: none;
    font-size: 24px;
    font-weight: 600;
    color: var(--ink);
    background: none;
  }
  .settle-seg {
    margin: 12px 0 16px;
  }
  .helper {
    font-size: 15px;
    color: var(--ink-2);
    margin: -6px 0 16px;
    line-height: 1.45;
  }
</style>
