<script lang="ts">
  import { money } from '../lib/format.ts';
  import { resultHero } from '../lib/results.ts';
  import BillCard from '../components/BillCard.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';

  import IdentityBar from '../components/IdentityBar.svelte';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();
  const picked = $derived(store.lines.some(line => line.mine));
  const allTaken = $derived(store.lines.every(line => line.left <= 0));
  const hero = $derived(resultHero(store.iAmPayer, (store.bill?.payer.name ?? 'the payer').split(' ')[0],
    store.myTotalSubunits, store.verifiedRemaining));
  const showShare = $derived(!!store.bill && (picked || store.iAmPayer || store.myTotalSubunits > 0));
  const pickLabel = $derived(!picked && !showShare ? 'Pick your items' : allTaken ? 'Change your items' : 'Pick more items');
  const summaryLabel = $derived(!showShare ? 'See what you owe'
    : store.iAmPayer || hero.paid || !store.myTotalSubunits ? 'See your items' : 'See your items and pay');
</script>

<div class="page">
  <IdentityBar name={store.identity?.name} onhome={() => store.goHome()} onchange={() => store.changeName()} />
  <div class="scroll">
    <h1 class="wb-h">Welcome back, {store.identity?.name ?? 'you'}</h1>

    {#if store.header}
      <BillCard header={store.header} showTotal />
    {/if}

    {#if store.error}
      <ErrorBanner message={store.error} />
    {/if}

    {#if store.header?.itemCount === 0}
      <button type="button" class="btn wb-go" aria-busy={store.busy} onclick={() => store.enterClaiming()}>See the bill</button>
    {:else}
      <div class="wb-card" aria-live="polite">
        {#if store.bill && showShare}
          <div>{hero.label}</div>
          <div class="mono">{money(hero.amount, store.currency)}</div>
        {:else if store.bill}
          <div>You haven't picked anything yet</div>
        {:else if !store.error}
          <div role="status">Loading your bill…</div>
        {/if}
        {#if store.bill || store.error}
          <button type="button" class="btn" onclick={() => showShare ? store.openSummary() : store.enterClaiming()}>
            {showShare ? summaryLabel : pickLabel}
          </button>
        {/if}
      </div>
      {#if store.bill || store.error}
        <button type="button" class="btn btn--tonal wb-go" onclick={() => showShare ? store.enterClaiming() : store.openSummary()}>
          {showShare ? pickLabel : summaryLabel}
        </button>
      {/if}
    {/if}
  </div>
</div>

<style>
  .wb-card {
    margin-top: 16px;
    min-height: 174px;
    padding: 20px 16px;
    display: flex;
    flex-direction: column;
    justify-content: center;
    text-align: center;
    background: var(--blue);
    color: white;
    border-radius: 22px;
    overflow-wrap: anywhere;
  }
  .wb-card .mono { font-size: 36px; font-weight: 600; }
  .wb-card .btn { margin-top: 14px; background: white; color: var(--blue); }
  .wb-h {
    overflow-wrap: anywhere;
    margin-top: 16px;
    font-size: 32px;
    font-weight: 700;
    letter-spacing: -0.02em;
    line-height: 1.15;
  }
  .wb-go {
    margin-top: 20px;
  }
</style>
