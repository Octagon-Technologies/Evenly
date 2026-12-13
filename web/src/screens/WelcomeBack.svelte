<script lang="ts">
  /**
   * Frame 3 — the session token did the work (spec §2.2).
   *
   * Four things only (owner, 2026-12-12): who you are, a way to switch, the bill, and what it cost. E5, one
   * phone passed around a table, is why the session is offered, never assumed: the "Viewing as" pill sits on
   * the way in, one tap from "Who are you?".
   */
  import BillCard from '../components/BillCard.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import Feather from '../components/Feather.svelte';
  import ViewAs from '../components/ViewAs.svelte';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();
</script>

<div class="page">
  <div class="scroll">
    <div class="wb-top">
      <span class="wb-logo"><Feather size={23} /></span>
      <ViewAs name={store.identity?.name ?? 'you'} onclick={() => store.release()} />
    </div>
    <h1 class="wb-h">Welcome back, {store.identity?.name ?? 'you'}</h1>

    {#if store.header}
      <BillCard header={store.header} showTotal />
    {/if}

    {#if store.error}
      <ErrorBanner message={store.error} />
    {/if}

    <button type="button" class="btn wb-go" aria-busy={store.busy} onclick={() => store.enterClaiming()}>
      {store.header?.itemCount === 0 ? 'See the bill' : 'Claim my items'}
    </button>
  </div>
</div>

<style>
  .wb-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }
  .wb-logo {
    flex: none;
    width: 40px;
    height: 40px;
    border-radius: 11px;
    background: #3762e3;
    color: #fff;
    display: grid;
    place-items: center;
  }
  .wb-h {
    margin-top: 28px;
    font-size: 32px;
    font-weight: 700;
    letter-spacing: -0.02em;
    line-height: 1.15;
  }
  .wb-go {
    margin-top: 20px;
  }
</style>
