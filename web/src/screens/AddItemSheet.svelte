<script lang="ts">
  import Sheet from '../components/Sheet.svelte';
  import Icon from '../components/Icon.svelte';
  import Avatar from '../components/Avatar.svelte';
  import ServingsSheet from './ServingsSheet.svelte';
  import { money, parseAmount } from '../lib/format.ts';
  import { servingSnapshot } from '../lib/lines.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store, onclose }: { store: ClaimStore; onclose: () => void } = $props();
  let label = $state('');
  let quantity = $state(1);
  let priceEach = $state('');
  let hint = $state('');
  let failure = $state('');
  let busy = $state(false);
  let addedId = $state<string | null>(null);
  let addedTotal = $state(0);
  let assigning = $state(false);
  let labelInput = $state<HTMLInputElement | null>(null);
  const unitSubunits = $derived(parseAmount(priceEach, store.currency));
  const total = $derived((unitSubunits ?? 0) * quantity);
  const line = $derived(store.lines.find(l => l.itemId === addedId));
  const locked = $derived(busy || !!store.editNotice || ['NETWORK', 'BACKEND', 'SESSION_REQUIRED', 'EXPIRED', 'GONE', 'CLAIMED_ELSEWHERE'].includes(failure));
  $effect(() => {
    const owner = store;
    owner.editingMoney = true;
    return () => { owner.editingMoney = false; };
  });

  // Sheet focuses its own panel on open; take focus after that so the keyboard opens on the name field.
  $effect(() => {
    const input = labelInput;
    if (!input) return;
    const frame = requestAnimationFrame(() => {
      input.focus({ preventScroll: true });
      input.scrollIntoView({ block: 'nearest' });
    });
    return () => cancelAnimationFrame(frame);
  });

  async function submit() {
    if (busy || store.editNotice) return;
    if (!label.trim()) { hint = 'Give it a name first, so everyone knows what it was.'; return; }
    if (unitSubunits === null || unitSubunits <= 0 || !Number.isSafeInteger(total)) {
      hint = 'Add what one cost, so it can be split.'; return;
    }
    hint = '';
    busy = true;
    const answer = await store.addMissingLine({ label: label.trim(), quantity, unitSubunits });
    busy = false;
    if (!answer.ok) { failure = answer.reason; return; }
    failure = '';
    addedId = answer.itemId;
    addedTotal = total;
  }

  async function reidentify() {
    if (await store.pickEditNameAgain()) { failure = ''; await submit(); }
    else hint = "Couldn't pick your name. Try again.";
  }
  function pick(userId: string) {
    if (!line) return;
    const members = line.slots[0] ?? [];
    store.setServings(line.itemId, [members.includes(userId) ? members.filter(u => u !== userId) : [...members, userId]], servingSnapshot(line));
  }
</script>

{#if addedId && assigning && quantity > 1}
  <ServingsSheet {store} itemId={addedId} {onclose} />
{:else if addedId && assigning}
  <Sheet title={label} {onclose}>
    <div class="who">Who had it?</div>
    <div class="chips">
      {#each store.peopleOnBill as p (p.userId)}
        {@const selected = line?.slots[0]?.includes(p.userId) ?? false}
        <button class="chip chip--pick" class:chip--picked={selected} aria-pressed={selected} onclick={() => pick(p.userId)}><Avatar name={p.name} me={p.userId === store.identity?.userId} />{p.userId === store.identity?.userId ? 'You' : p.name}</button>
      {/each}
    </div>
    {#if store.failedSave?.itemId === addedId}
      <div class="note note--red" role="alert"><b>Serving 1 didn't save</b><button class="link" onclick={() => store.retrySave()}>Try again</button></div>
    {:else if store.error}<div class="note note--red" role="alert">{store.error}</div>{/if}
    <button class="btn" aria-busy={store.saving} onclick={onclose}>Done</button>
  </Sheet>
{:else if addedId}
  <Sheet title={label.trim() + ' added'} {onclose} showTitle={false}>
    <div class="done-icon"><Icon name="check" size={28}/></div>
    <div class="added-title">{label.trim()} added</div>
    <p class="sheet-sub">Added <span class="mono">{money(addedTotal, store.currency)}</span> to the bill</p>
    {#if line}
      <div class="who center">Who had {quantity > 1 ? 'them' : 'it'}?</div>
      <button class="btn" onclick={() => assigning = true}>{quantity > 1 ? 'Assign people now' : 'Pick who had it'}</button>
      <button class="btn btn--ghost" onclick={onclose}>Leave it for friends to claim</button>
    {:else}
      <p class="sheet-sub">This item has since been removed from the bill.</p>
      <button class="btn" onclick={onclose}>Done</button>
    {/if}
  </Sheet>
{:else}
  <Sheet title="Add what's missing" onclose={() => { if (!busy) onclose(); }}>
    <fieldset disabled={locked}>
      <div class="field">
        <label class="flbl" for="add-label">What was it?</label>
        <input id="add-label" class="inp" maxlength="80" placeholder="e.g. Chips" bind:this={labelInput} bind:value={label} />
      </div>
      <div class="fieldrow">
        <div style="flex:1">
          <span class="flbl">How many?</span>
          <div class="stepper"><button aria-label="One fewer" onclick={() => quantity = Math.max(1, quantity - 1)}><Icon name="minus" size={18}/></button><b>{quantity}</b><button aria-label="One more" onclick={() => quantity++}><Icon name="plus" size={18}/></button></div>
        </div>
        <div style="flex:1.15;min-width:0">
          <label class="flbl" for="add-price">Price each</label>
          <input id="add-price" class="inp mono" inputmode="decimal" placeholder="0.00" bind:value={priceEach} />
        </div>
      </div>
    </fieldset>
    <div class="impact"><span>Total</span><b class="mono">{money(total, store.currency)}</b></div>
    {#if hint}<div class="note note--amber" role="alert">{hint}</div>{/if}
    {#if failure || store.editNotice}
      <div class="note note--red" role="alert">
        {#if store.editNotice}<b>{store.editNotice}</b>
        {:else if failure === 'SESSION_REQUIRED'}<b>Your session on this bill ended.</b><button class="link" onclick={reidentify}>Pick my name again</button>
        {:else if failure === 'EXPIRED' || failure === 'GONE'}<b>{failure === 'EXPIRED' ? 'This bill link has expired.' : 'This bill link no longer works.'}</b>
        {:else if failure === 'CLAIMED_ELSEWHERE'}<b>Edit this bill in the app.</b>
        {:else}<b>{label.trim() || 'It'} didn't save. Nothing was added.</b><p>Check your connection, then tap Try again. It won't be added twice.</p>{/if}
      </div>
    {/if}
    {#if !store.editNotice && !['SESSION_REQUIRED','EXPIRED','GONE','CLAIMED_ELSEWHERE'].includes(failure)}
      <button class="btn" aria-busy={busy} onclick={submit}>{failure ? 'Try again' : label.trim() ? 'Add ' + label.trim() : 'Add item'}</button>
    {/if}
  </Sheet>
{/if}

<style>
  fieldset { border: 0; margin: 0; padding: 0; min-width: 0; }
  .stepper { display: flex; justify-content: space-between; align-items: center; border-radius: 12px; border: 1px solid var(--border); min-height: 48px; background: var(--surface); }
  .stepper button { min-width: 44px; min-height: 44px; border: 0; background: transparent; color: var(--blue); display: grid; place-items: center; }
  .impact { display: flex; justify-content: space-between; padding: 14px; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; margin: 14px 0; font-size: 17px; }
  .done-icon { display: grid; place-items: center; margin: 4px auto 10px; border-radius: 50%; color: var(--blue); background: var(--blue-tint-2); width: 60px; height: 60px; }
  .added-title { font-size: 21px; font-weight: 700; text-align: center; }
  .who { font-size: 17px; font-weight: 700; margin: 12px 0; }
  .center { text-align: center; }
  .chips { display: flex; flex-wrap: wrap; gap: 8px; margin: 12px 0; }
  .btn + .btn { margin-top: 8px; }
  .note .link { display: block; min-height: 44px; }
</style>
