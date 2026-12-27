<script lang="ts">
  /**
   * One-time splits only since 2026-12-27: a group bill ends on the group's Balances (`store.setDone`), because
   * what one bill says you owe can be the opposite of where you stand. The group wording below is the fallback
   * for a `web-claim` too old to send `groupToken`.
   *
   * Frame 8, the number they came for: direction B of `design/web-claim-summary-directions.html` (owner,
   * 2026-12-13). A blue header holds the expense title, the group, what you owe and to whom; the card under
   * it is what you had, with who you shared each line with as chips; Pay sits in the dock.
   *
   * **Tax and tip are itemised, not buried.** "$4.50 juice, $34.20 total" reads as a bug unless the extras
   * are broken out, and the wording mirrors the app exactly: tax is a share of what you ate, tip splits evenly.
   *
   * `I'm done` is a nudge-silencer, not a lock (§3.3, E31), so the back arrow and "Edit claims" both go back
   * to the list. From home the arrow returns home and "Pick your items" replaces the summary with the list.
   */
  import { onMount } from 'svelte';
  import IdentityBar from '../components/IdentityBar.svelte';
  import { resultHero } from '../lib/results.ts';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import Avatar from '../components/Avatar.svelte';
  import Icon from '../components/Icon.svelte';
  import MyPayment from './MyPayment.svelte';
  import PaySheet from './PaySheet.svelte';
  import { money } from '../lib/format.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();

  let paying = $state(false);

  const myLines = $derived(store.lines.filter((l) => l.mine && l.myShareSubunits > 0));
  const payerName = $derived(store.bill?.payer.name ?? 'the payer');
  const payerFirst = $derived(payerName.split(' ')[0]);
  const remaining = $derived(store.verifiedRemaining);
  const hero = $derived(resultHero(store.iAmPayer, payerFirst, store.myTotalSubunits, remaining));
  const payerExpense = $derived(store.details?.expenses.find(e => e.id === store.bill?.expense.id));
  const otherShares = $derived(payerExpense?.shares.filter(s => s.userId !== store.identity?.userId && s.owedSubunits > 0) ?? []);
  const stillOwed = $derived(otherShares.reduce((sum, s) => sum + Math.max(0, s.remainingSubunits), 0));
  function names(ids: string[]) {
    return ids.map(id => store.peopleOnBill.find(p => p.userId === id)?.name ?? 'Someone').join(' and ');
  }
  const paidBack = $derived(otherShares.filter(s => s.remainingSubunits <= 0));
  const owing = $derived(otherShares.filter(s => s.remainingSubunits > 0));
  onMount(() => { if (store.iAmPayer) void store.loadPayerDetails(); });
  const subtitle = $derived(store.isQuickSplit ? null : (store.header?.groupName ?? null));

  /** At most two people named, then "+N", so a shared plate stays one line however big the table. */
  const CHIP_MAX = 2;
  function others(itemId: string): string[] {
    const line = store.lines.find((l) => l.itemId === itemId);
    return (line?.chips ?? []).filter((c) => !c.isMe).map((c) => c.name.split(' ')[0]);
  }
</script>

<div class="page sm">
  <IdentityBar name={store.identity?.name} onhome={() => store.goHome()} onchange={() => store.changeName()} />
  <div class="sm-top">
    <div class="sm-bar">
      <button type="button" class="sm-ib" aria-label={store.directSummary ? "Back to bill home" : "Back to your items"} onclick={() => history.back()}>
        <Icon name="back" size={22} />
      </button>
      <div class="sm-ttl">
        <b>{store.header?.title}</b>
        {#if subtitle}<span>{subtitle}</span>{/if}
      </div>
      <span class="sm-ib" aria-hidden="true"></span>
    </div>
    <div class="sm-owe">
      <div class="sm-k">{hero.label}</div>
      <div class="sm-v mono">{money(hero.amount, store.currency)}</div>
      {#if !store.sharesOnly}
        <button type="button" class="sm-edit" onclick={() => store.directSummary ? store.backToClaiming() : history.back()}><Icon name="edit" size={16} />{store.directSummary ? "Pick your items" : "Edit claims"}</button>
      {/if}
      {#if store.iAmPayer}
        <div class="sm-paid">You paid <b>{money(store.header?.totalSubunits ?? 0, store.currency)}</b></div>
        {#if payerExpense && payerExpense.shares.length > 0}
          <div class="sm-paid">Still owed <b>{money(stillOwed, store.currency)}</b></div>
        {/if}
      {:else if hero.paid}
        <div class="sm-paid"><Icon name="check" size={16} />All paid</div>
      {:else if remaining !== null && remaining < store.myTotalSubunits}
        <div class="sm-paid">Of your original share of <b>{money(store.myTotalSubunits, store.currency)}</b></div>
      {/if}
    </div>
  </div>

  <div class="scroll sm-scroll">
    {#if store.payerNotice}
      <!-- E25: she tapped "I paid" and lost the causal race. Said plainly, and reassuring. -->
      <div class="note note--amber" role="alert">{store.payerNotice}</div>
    {/if}
    {#if store.error}
      <ErrorBanner message={store.error} onretry={() => store.refresh()} />
    {/if}

    <div class="sm-sec">What you had</div>
    <div class="card sm-card">
      {#each myLines as line (line.itemId)}
        {@const names = others(line.itemId)}
        <div class="sm-li">
          <div class="sm-r"><span>{line.label}</span><span class="mono">{money(line.myShareSubunits, store.currency)}</span></div>
          {#if names.length > 0}
            <div class="sm-chips" aria-label={`Shared with ${names.join(', ')}`}>
              {#each names.slice(0, CHIP_MAX) as n, i (i)}
                <span class="sm-chip"><Avatar name={n} tint />{n}</span>
              {/each}
              {#if names.length > CHIP_MAX}<span class="sm-chip sm-chip--more">+{names.length - CHIP_MAX}</span>{/if}
            </div>
          {/if}
        </div>
      {/each}

      {#if store.myBreakdown && store.myBreakdown.taxSubunits !== 0}
        <div class="sm-li sm-li--x"><div class="sm-r"><span>Tax · share of what you ate</span><span class="mono">{money(store.myBreakdown.taxSubunits, store.currency)}</span></div></div>
      {/if}
      {#if store.myBreakdown && store.myBreakdown.tipSubunits !== 0}
        <div class="sm-li sm-li--x"><div class="sm-r"><span>Tip · split evenly</span><span class="mono">{money(store.myBreakdown.tipSubunits, store.currency)}</span></div></div>
      {/if}
      {#if store.myBreakdown && store.myBreakdown.discountSubunits !== 0}
        <div class="sm-li sm-li--x"><div class="sm-r"><span>Discount · share of what you ate</span><span class="mono">−{money(store.myBreakdown.discountSubunits, store.currency)}</span></div></div>
      {/if}
      {#if store.sharesOnly}
        <div class="sm-li"><div class="sm-r"><span>Your share of {money(store.header?.totalSubunits ?? 0, store.currency)}</span><span class="mono">{money(store.myTotalSubunits, store.currency)}</span></div></div>
      {/if}
      <div class="sm-li sm-li--tot"><div class="sm-r"><span>Your total</span><span class="mono">{money(store.myTotalSubunits, store.currency)}</span></div></div>
    </div>

    {#if store.iAmPayer}
      <div class="note note--green">
        You paid for this one.
        {#if paidBack.length} {names(paidBack.map(s => s.userId))} paid you back.{/if}
        {#if owing.length} {names(owing.map(s => s.userId))} still {owing.length === 1 ? 'owes' : 'owe'} you.{/if}
        {#if !payerExpense || !payerExpense.shares.length} Payment details will appear once the shares are available.{/if}
      </div>
    {:else}
      <MyPayment {store} />
    {/if}
  </div>

  {#if !store.iAmPayer && store.myTotalSubunits > 0 && remaining === null}
    <div class="dock">
      {#if store.checkingPayments}
        <span role="status">Checking payments…</span>
      {:else}
        <ErrorBanner message="We couldn't confirm how much is left. Check again before paying." onretry={() => store.refresh()} />
      {/if}
    </div>
  {:else if !store.iAmPayer && remaining !== null && remaining > 0}
    <div class="dock">
      <button type="button" class="btn" onclick={() => (paying = true)}>Pay {payerFirst}</button>
    </div>
  {/if}
</div>

{#if paying && !store.iAmPayer && remaining !== null && remaining > 0}
  <PaySheet {store} onclose={() => (paying = false)} />
{/if}

<style>
  .sm {
    background: var(--surface);
  }
  .sm-top {
    flex-shrink: 0;
    background: var(--blue);
    color: #fff;
    border-radius: 24px;
    margin: 12px 12px 0;
    padding: 4px 8px 24px;
  }
  .sm-bar {
    display: flex;
    align-items: center;
    gap: 6px;
    min-height: 52px;
  }
  .sm-ib {
    width: 44px;
    height: 44px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border: none;
    background: none;
    color: #fff;
    border-radius: 22px;
    cursor: pointer;
  }
  .sm-ttl {
    flex: 1;
    min-width: 0;
    text-align: center;
  }
  .sm-ttl b {
    display: block;
    font-size: 17px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .sm-ttl span {
    display: block;
    font-size: 15px;
    color: rgba(255, 255, 255, 0.85);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  /* Owner, 2026-12-13: a white rounded button with blue text, not a bare label. */
  .sm-edit {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    gap: 6px;
    margin-top: 12px;
    min-height: 44px;
    padding: 0 14px;

    border: none;
    border-radius: 22px;
    background: #fff;
    color: var(--blue);
    font: inherit;
    font-size: 15px;
    font-weight: 600;
    cursor: pointer;
  }
  .sm-edit:active {
    background: var(--blue-tint);
  }
  .sm-owe {
    text-align: center;
    margin-top: 24px;
  }
  .sm-k {
    font-size: 16px;
    color: rgba(255, 255, 255, 0.88);
  }
  .sm-v {
    font-size: clamp(26px, calc(14.3vw - 19px), 36px);
    overflow-wrap: anywhere;
    font-weight: 600;
    letter-spacing: -1px;
    line-height: 1.15;
  }
  .sm-paid {
    display: flex;
    align-items: center;
    justify-content: center;
    flex-wrap: wrap;
    gap: 6px;
    margin-top: 10px;
    font-size: 15px;
    color: rgba(255, 255, 255, 0.92);
  }
  .sm-paid b {
    font-weight: 600;
    color: #fff;
  }
  .sm-scroll {
    padding-top: 16px;
  }
  .sm-sec {
    font-size: 15px;
    font-weight: 600;
    color: var(--ink);
    text-transform: uppercase;
    letter-spacing: 0.4px;
    margin: 2px 4px 8px;
  }
  .sm-card {
    padding: 2px 16px;
    border-radius: 20px;
  }
  .sm-li {
    padding: 13px 0;
    border-bottom: 1px solid var(--border);
  }
  .sm-li:last-child {
    border-bottom: none;
  }
  .sm-r {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    font-size: 17px;
    font-weight: 500;
    color: var(--ink);
  }
  .sm-li--x .sm-r {
    font-size: 15px;
    font-weight: 400;
    color: var(--ink-2);
  }
  .sm-li--tot .sm-r {
    font-size: 18px;
    font-weight: 700;
  }
  .sm-chips {
    display: flex;
    gap: 6px;
    margin-top: 8px;
    overflow: hidden;
  }
  .sm-chip {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 30px;
    padding: 0 11px 0 4px;
    border-radius: 15px;
    background: var(--surface);
    border: 1px solid var(--border);
    font-size: 15px;
    font-weight: 500;
    color: var(--ink);
    white-space: nowrap;
    min-width: 0;
  }
  .sm-chip--more {
    padding: 0 11px;
    color: var(--ink-2);
  }
</style>
