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

  import IdentityBar from '../components/IdentityBar.svelte';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();
</script>

<div class="page">
  <IdentityBar name={store.identity?.name} onchange={() => store.changeName()} />
  <div class="scroll">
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
