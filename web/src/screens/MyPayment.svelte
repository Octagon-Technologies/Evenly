<script lang="ts">
  /**
   * What you've paid back on this bill, each changeable (`docs/features/one-time-splits.md` B4, mockup 11).
   * Paying itself is `PaySheet`, opened from the summary's Pay button. The guest records what they paid the payer; the same browser keeps the session, so
   * reopening the link lets her change or remove it. The person owed corrects it from the app.
   *
   * This is one bill's payment, not settle-up: no balances and no other bills (`web/AGENTS.md`). No
   * optimistic write either: the card shows what the server returned.
   */
  import { onMount } from 'svelte';
  import { amount, money, parseAmount, paymentAppName } from '../lib/format.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();

  const latest = $derived(store.myPayments?.payments[0] ?? null);

  let action = $state<{ kind: 'edit'; payment: NonNullable<typeof latest> } | null>(null);
  const open = $derived(action !== null);
  let text = $state('');
  let problem = $state<string | null>(null);
  // Removing puts the money back as owed, so it takes a second tap.
  let confirmRemove = $state(false);

  onMount(() => {
    void store.loadPayments();
  });

  function time(ms: number): string {
    return new Date(ms).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  }

  function cancel() {
    action = null;
    confirmRemove = false;
    problem = null;
  }

  function startChanging(payment: NonNullable<typeof latest>) {
    text = amount(payment.hereSubunits, store.currency);
    problem = null;
    confirmRemove = false;
    action = { kind: 'edit', payment };
  }

  async function save() {
    if (!action || store.busy) return;
    const subunits = parseAmount(text, store.currency);
    if (subunits === null || subunits <= 0) {
      problem = 'Enter what you paid.';
      return;
    }
    problem = await store.changePayment(action.payment.id, subunits);
    if (problem === null) cancel();
  }

  async function remove() {
    if (action?.kind !== 'edit' || store.busy) return;
    if (!confirmRemove) {
      confirmRemove = true;
      return;
    }
    confirmRemove = false;
    problem = await store.changePayment(action.payment.id, 0);
    if (problem === null) cancel();
  }
</script>

<!-- Every payment on this bill, each changeable. -->
{#if (store.myPayments?.payments.length ?? 0) > 0}
  <div class="card mp">
    <div class="mp-k">Your payments</div>
    {#each store.myPayments?.payments ?? [] as p (p.id)}
      {#if action?.kind === 'edit' && action.payment.id === p.id}
        <div class="mp-sub">You recorded {money(p.hereSubunits, store.currency)} at {time(p.settledAt)}.</div>
        {#if p.linked}
          <div class="mp-sub">It was part of one payment that settled more than one bill. Removing it puts every one of them back as owed.</div>
        {:else}
          <input class="inp mono" type="text" inputmode="decimal" aria-label="What you paid" bind:value={text} />
        {/if}
        {#if problem}<div class="note note--amber" role="alert">{problem}</div>{/if}
        {#if !p.linked}<button type="button" class="btn" disabled={store.busy} onclick={save}>Save</button>{/if}
        <button type="button" class="link mp-remove" disabled={store.busy} onclick={remove}>
          {confirmRemove ? (p.linked ? 'Remove the whole payment' : `Remove this ${money(p.hereSubunits, store.currency)} payment`) : "I didn't pay this"}
        </button>
        <button type="button" class="link" onclick={cancel}>Cancel</button>
      {:else}
        <div class="mp-row">
          <span class="mp-sub">
            <b class="mono">{money(p.hereSubunits, store.currency)}</b>{p.app ? ` with ${paymentAppName(p.app)}` : ''} at {time(p.settledAt)}
          </span>
          <button type="button" class="link" disabled={open} onclick={() => startChanging(p)}>Change</button>
        </div>
      {/if}
    {/each}
  </div>
{/if}

<style>
  .mp-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    min-height: 44px;
  }
  .mp {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 16px;
  }
  .mp-k {
    font-weight: 600;
    color: var(--ink);
  }
  .mp-sub {
    color: var(--ink-2);
    font-size: 13px;
  }
  .mp-remove {
    align-self: center;
    color: var(--danger, var(--ink-2));
  }
</style>
