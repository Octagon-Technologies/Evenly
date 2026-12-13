<script lang="ts">
  /**
   * "Pay {payer}" from the claim summary (`design/web-claim-summary-directions.html`, Pay sheet). One sheet
   * for every payer: pick the amount, pay, then confirm. Nothing is recorded until the guest confirms.
   *
   * With Venmo, Cash App or PayPal the button opens that app pre-filled (`payLink.ts`), and the sheet
   * waits on "Did it go through?" for when the guest comes back. Zelle has no link, so it is copy the
   * handle, pay in the bank app, confirm. With no payment app the sheet only records.
   *
   * The amount field is always editable; "All of it" / "Part of it" are there for guests who don't
   * realise that, and typing anything but the full amount flips to "Part of it".
   */
  import { tick, untrack } from 'svelte';
  import Sheet from '../components/Sheet.svelte';
  import { amount, money, parseAmount, paymentAppName, symbol } from '../lib/format.ts';
  import { linkApp, payLink } from '../lib/payLink.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store, onclose }: { store: ClaimStore; onclose: () => void } = $props();

  const remaining = $derived(store.myPayments?.remainingSubunits ?? store.myTotalSubunits);
  const payer = $derived(store.bill?.payer ?? null);
  const first = $derived((payer?.name ?? 'them').split(' ')[0]);
  const app = $derived(payer?.app?.toLowerCase() ?? null);
  const handle = $derived(payer?.handle ?? null);
  const appName = $derived(paymentAppName(app));

  let text = $state(untrack(() => amount(remaining, store.currency)));
  let part = $state(false);
  let step = $state<'amount' | 'confirm'>('amount');
  let problem = $state<string | null>(null);
  let copied = $state(false);
  let input = $state<HTMLInputElement | null>(null);

  const subunits = $derived(parseAmount(text, store.currency));
  const shown = $derived(subunits && subunits > 0 ? money(subunits, store.currency) : '');
  const note = $derived(
    store.isQuickSplit ? `Evenly: ${store.header?.title ?? ''}` : `Evenly: ${store.header?.groupName ?? ''} · ${store.header?.title ?? ''}`,
  );
  const link = $derived(payLink(app, handle, subunits ?? 0, store.currency, note));
  // The payer has an app with a link, even if the amount typed so far can't make one yet.
  const hasLinkApp = $derived(!!linkApp(app) && !!handle && store.currency.toUpperCase() === 'USD');

  function onInput() {
    part = subunits !== remaining;
    problem = null;
  }

  function all() {
    part = false;
    text = amount(remaining, store.currency);
    problem = null;
  }

  async function partOf() {
    part = true;
    problem = null;
    await tick();
    input?.focus();
    input?.select();
  }

  /** The amount to pay, or null after saying what's wrong with it. */
  function checked(): number | null {
    if (subunits === null || subunits <= 0) {
      problem = 'Enter how much you paid.';
      return null;
    }
    if (subunits > remaining) {
      problem = `That's more than the ${money(remaining, store.currency)} you owe.`;
      return null;
    }
    return subunits;
  }

  function openApp() {
    if (checked() === null || !link) return;
    // https links open the app when it's installed and the site when it isn't; a new tab keeps this page.
    if (link.startsWith('https:')) window.open(link, '_blank', 'noopener');
    else window.location.href = link;
    step = 'confirm';
  }

  async function record() {
    const value = checked();
    if (value === null || store.busy) return;
    problem = await store.pay(value, app);
    if (problem === null) onclose();
    else step = 'amount';
  }

  async function copyHandle() {
    if (!handle) return;
    try {
      await navigator.clipboard.writeText(handle);
      copied = true;
      setTimeout(() => (copied = false), 2000);
    } catch {
      copied = false;
    }
  }
</script>

<Sheet title={step === 'confirm' ? 'Did it go through?' : `Pay ${first}`} onclose={() => { if (!store.busy) onclose(); }}>
  {#if step === 'confirm'}
    <p class="ps-hint">Once {appName} shows it sent, confirm here so {first} sees you paid.</p>
    {#if problem}<div class="note note--amber" role="alert">{problem}</div>{/if}
    <button type="button" class="btn" aria-busy={store.busy} onclick={record}>Yes, I paid {shown}</button>
    <button type="button" class="btn btn--ghost" onclick={() => (step = 'amount')}>Not yet</button>
  {:else}
    <div class="amtin">
      <span class="mono amtin-s">{symbol(store.currency)}</span>
      <input
        bind:this={input}
        class="mono"
        type="text"
        inputmode="decimal"
        placeholder="0.00"
        aria-label="How much you're paying"
        bind:value={text}
        oninput={onInput}
      />
      <span class="amtin-of">of <b class="mono">{money(remaining, store.currency)}</b></span>
    </div>
    <div class="seg ps-seg" role="tablist">
      <button type="button" role="tab" aria-selected={!part} onclick={all}>All of it</button>
      <button type="button" role="tab" aria-selected={part} onclick={partOf}>Part of it</button>
    </div>

    {#if handle}
      <div class="ps-method">
        <div class="grow">
          <b>{appName}</b>
          <span>{handle}</span>
        </div>
        <button type="button" class="link" onclick={copyHandle}>{copied ? 'Copied' : 'Copy'}</button>
      </div>
      {#if !hasLinkApp}
        <p class="ps-hint">Send it with {appName} to this {app === 'zelle' ? 'email or number' : 'handle'}, then come back.</p>
      {/if}
    {:else}
      <p class="ps-hint">Pay {first} directly, then mark it here.</p>
    {/if}

    {#if problem}<div class="note note--amber" role="alert">{problem}</div>{/if}

    {#if hasLinkApp}
      <button type="button" class="btn" onclick={openApp}>Open {appName}{shown ? ` to pay ${shown}` : ''}</button>
      <button type="button" class="btn btn--text" aria-busy={store.busy} onclick={record}>Mark as paid</button>
    {:else}
      <button type="button" class="btn" aria-busy={store.busy} onclick={record}>I paid {shown}</button>
    {/if}
  {/if}
</Sheet>

<style>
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
  .amtin-of {
    font-size: 15px;
    color: var(--ink-2);
    white-space: nowrap;
  }
  .amtin-of b {
    color: var(--ink);
    font-weight: 500;
  }
  .ps-seg {
    margin: 12px 0 14px;
  }
  .ps-method {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 14px;
    border: 1px solid var(--border);
    border-radius: 16px;
    margin-bottom: 12px;
  }
  .ps-method b {
    display: block;
    font-size: 16px;
  }
  .ps-method span {
    font-size: 15px;
    color: var(--ink-2);
    word-break: break-all;
  }
  .ps-method .link {
    font-size: 16px;
    min-height: 44px;
  }
  .ps-hint {
    font-size: 15px;
    color: var(--ink-2);
    text-align: center;
    line-height: 1.45;
    margin: 0 0 14px;
  }
</style>
