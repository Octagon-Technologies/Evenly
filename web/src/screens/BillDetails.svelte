<script lang="ts">
  /**
   * "Edit expense" from the claim page: the group page's bill screen (`ExpenseSheet`) over this one bill, so the
   * guest gets the same Edit expense form and change log with Undo (docs/features/web-claim-edit-expense.md).
   * The group actions run on the bill token, which `web-claim` confines to this bill.
   */
  import { onMount, untrack } from 'svelte';
  import ExpenseSheet from './group/ExpenseSheet.svelte';
  import FeatherLoader from '../components/FeatherLoader.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import Screen from '../components/Screen.svelte';
  import { GroupStore } from '../lib/group.svelte.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { claim, onclose }: { claim: ClaimStore; onclose: () => void } = $props();

  const store = new GroupStore(claim.billToken, claim.sessionToken ?? '', untrack(() => claim.details));
  let toast = $state<string | null>(null);

  onMount(() => {
    void store.load();
  });

  const expense = $derived(store.view?.expenses[0] ?? null);

  /** A change here moves the claim page's numbers too, so it re-reads before the guest sees it again. */
  function saved(message: string) {
    toast = message;
    setTimeout(() => (toast = null), 3500);
    void claim.refresh();
    void store.load();
  }
</script>

{#if expense}
  <ExpenseSheet {store} {expense} {onclose} onsaved={saved} onitems={onclose} />
  {#if toast}<div class="bd-toast" role="status">{toast}</div>{/if}
{:else}
  <Screen title={claim.header?.title ?? 'Expense'} onback={onclose}>
    {#if store.phase === 'failed' || store.phase === 'gone'}
      <ErrorBanner message="Couldn't open the expense." onretry={() => store.load()} />
    {:else}
      <div class="bd-load"><FeatherLoader label="Opening the expense…" /></div>
    {/if}
  </Screen>
{/if}

<style>
  .bd-load {
    display: flex;
    justify-content: center;
    padding: 48px 0;
  }
  .bd-toast {
    position: fixed;
    left: 50%;
    bottom: 24px;
    transform: translateX(-50%);
    z-index: 60;
    max-width: 440px;
    padding: 12px 16px;
    border-radius: 14px;
    background: var(--ink);
    color: #fff;
    font-size: 15px;
  }
</style>
