<script lang="ts">
  /**
   * A one-time bill with nothing to claim (even or by-amount shares), once the guest has said who they are.
   *
   * It is the app's bill screen (`ExpenseDetailScreen.kt`, through the group page's `ExpenseSheet`), not a
   * summary card: the guest sees the whole split, edits it, pays any part of what they owe, and sees every
   * payment on it. The group actions run on the bill token, which the server confines to this one bill.
   *
   * Polls every 5s while visible and on focus, so a payment recorded anywhere shows without a refresh.
   */
  import { onMount } from 'svelte';
  import ExpenseSheet from './group/ExpenseSheet.svelte';
  import InstallLine from '../components/InstallLine.svelte';
  import Icon from '../components/Icon.svelte';
  import Gone from './Gone.svelte';
  import { GroupStore } from '../lib/group.svelte.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { claim }: { claim: ClaimStore } = $props();

  // The session is fixed for the life of this screen: "Not you?" tears it down and re-resolves.
  const store = new GroupStore(claim.billToken, claim.sessionToken ?? '');
  let toast = $state<string | null>(null);

  onMount(() => {
    // The claim store's own 5s poll reads a different endpoint; this page reads the group view instead.
    claim.stopPolling();
    void store.load();
    const tick = () => {
      if (!document.hidden && !store.busy && store.phase !== 'gone') void store.load();
    };
    const timer = setInterval(tick, 5_000);
    document.addEventListener('visibilitychange', tick);
    window.addEventListener('focus', tick);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', tick);
      window.removeEventListener('focus', tick);
    };
  });

  const expense = $derived(store.view?.expenses[0] ?? null);

  /** The app's "Share the link": the phone's share sheet, or a copy where there is none (a computer). */
  async function shareLink() {
    const url = `${window.location.origin}${window.location.pathname}`;
    const title = expense?.title ?? 'Our bill';
    if (navigator.share) {
      try {
        await navigator.share({ title, text: `${title} on Evenly. See your share and pay it here.`, url });
      } catch {
        // Cancelled from the share sheet: nothing to say.
      }
      return;
    }
    try {
      await navigator.clipboard.writeText(url);
      saved('Link copied');
    } catch {
      saved(`Copy this link: ${url}`);
    }
  }

  function saved(message: string) {
    toast = message;
    setTimeout(() => (toast = null), 3500);
  }
</script>

{#if store.phase === 'gone'}
  <Gone reason="gone" />
{:else if expense}
  <ExpenseSheet {store} {expense} standalone onclose={() => {}} onsaved={saved}>
    {#snippet afterHero()}
      <button type="button" class="btn btn--tonal" style="margin-top:12px" onclick={shareLink}>
        <Icon name="share" size={18} />Share the link
      </button>
    {/snippet}
    {#snippet footer()}
      <div class="otb-foot">
        <button type="button" class="btn btn--ghost btn--sm" onclick={() => claim.release()}>
          Not {claim.identity?.name ?? 'you'}? Use a different name
        </button>
        <InstallLine benefit="Keep every bill you've split, in one place." />
      </div>
    {/snippet}
  </ExpenseSheet>
  {#if toast}<div class="otb-toast" role="status">{toast}</div>{/if}
{:else if store.phase === 'failed'}
  <div class="page">
    <div class="scroll center" style="padding-top:80px">
      <p class="sub">Couldn't load the bill.</p>
      <button type="button" class="btn" style="margin-top:14px" onclick={() => store.load()}>Try again</button>
    </div>
  </div>
{:else}
  <div class="page">
    <div class="scroll center" style="padding-top:80px">
      <div class="spin" style="margin:0 auto 14px"></div>
      <p class="sub">Opening the bill…</p>
    </div>
  </div>
{/if}

<style>
  .otb-foot {
    margin-top: 24px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .otb-toast {
    position: fixed;
    left: 50%;
    transform: translateX(-50%);
    bottom: calc(40px + env(safe-area-inset-bottom));
    background: var(--ink);
    color: #fff;
    padding: 11px 16px;
    border-radius: 12px;
    font-size: 14px;
    max-width: calc(100% - 32px);
    z-index: 30;
  }
</style>
