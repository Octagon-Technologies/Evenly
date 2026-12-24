<script lang="ts">
  /**
   * `ServingsSheet` (ui/screen/bill/BillServingsSheet.kt): one card per serving of a multi-serving line,
   * each assignable to anyone on the bill. Every tap writes the whole line at once
   * (`set_web_item_servings`), the app's live-commit pattern, so there is no separate confirm step. A tap
   * redraws at once and saves behind it (store.svelte.ts `setServings`).
   * Leads with servings, cost each and the line total, so opening an item is also how you inspect it.
   */
  import AddSomeoneSheet from './AddSomeoneSheet.svelte';
  import Icon from '../components/Icon.svelte';
  import Sheet from '../components/Sheet.svelte';
  import Avatar from '../components/Avatar.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import SaveStatus from '../components/SaveStatus.svelte';
  import { money } from '../lib/format.ts';
  import { overMessage, servingSnapshot, type LineView } from '../lib/lines.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  interface Props {
    store: ClaimStore;
    itemId: string;
    onclose: () => void;
  }

  const { store, itemId, onclose }: Props = $props();

  // Read live from the store so a save (or another guest's poll) redraws the servings in place.
  const line = $derived(store.lines.find((l) => l.itemId === itemId) as LineView | undefined);
  const people = $derived(store.peopleOnBill);
  const meId = $derived(store.identity?.userId ?? '');
  let picking = $state<{ line: LineView; index: number } | null>(null);
  let expanded = $state<number | null>(null);
  let initialized = false;
  $effect(() => {
    if (!initialized && line) {
      initialized = true;
      const empty = line.slots.findIndex(slot => !slot.length);
      expanded = empty < 0 ? 0 : empty;
    }
  });

  const perUnit = $derived(line && line.quantity > 0 ? Math.round(line.lineTotalSubunits / line.quantity) : 0);
  const assignedCount = $derived(line ? line.slots.filter((s) => s.length > 0).length : 0);

  function nameOf(userId: string): string {
    if (userId === meId) return 'You';
    return people.find((p) => p.userId === userId)?.name ?? 'Someone';
  }

  function rowNames(members: string[]) {
    return [...members].sort((a, b) => Number(a === meId) - Number(b === meId))
      .map(id => id === meId ? 'you' : nameOf(id)).join(' + ');
  }

  function toggle(index: number, userId: string) {
    if (!line || line.status === "OVERCLAIMED") return;
    const slots = line.slots.map((s) => [...s]);
    slots[index] = slots[index].includes(userId) ? slots[index].filter((u) => u !== userId) : [...slots[index], userId];
    store.setServings(line.itemId, slots, servingSnapshot(line));
  }
</script>

{#if line}
  {@const over = line.status === "OVERCLAIMED"}
  <Sheet title={line.label} onclose={() => { if (!picking) onclose(); }}>
    <div inert={!!picking}>
    <div class="stats">
      <div class="stat"><b>{line.quantity}</b><span>{line.quantity === 1 ? 'serving' : 'servings'}</span></div>
      <div class="stat"><b class="mono">{money(perUnit, store.currency)}</b><span>each</span></div>
      <div class="stat"><b class="mono">{money(line.lineTotalSubunits, store.currency)}</b><span>total</span></div>
    </div>

    <div class="head">
      {#if over}
        <div class="warning"><span aria-hidden="true">⚠</span>{overMessage(line)}</div>
      {/if}
      <div class="h">{over ? 'Who had each serving?' : 'Tap a name for each serving'}{#if over}<SaveStatus saving={store.busy} />{/if}</div>
      {#if !over}<div class="s" class:s--warn={assignedCount < line.quantity}>
        {assignedCount < line.quantity ? `${assignedCount} of ${line.quantity} assigned` : `All ${line.quantity} assigned`}<SaveStatus
          saving={store.saving}
        />
      </div>{/if}
    </div>

    <div class="servings">
      {#each line.slots as members, i (i)}
        {@const open = expanded === i}
        {#if over}
          <div class="serving repair-row">
            <span class="repair-label">Serving {i + 1}</span>
            <span class="repair-people">{#each members as id (id)}<Avatar name={nameOf(id)} me={id === meId} />{/each}
              <span>{rowNames(members)}</span>
            </span>
            <button type="button" class="off" aria-label="Take off {rowNames(members)}" aria-busy={store.busy} onclick={() => store.takeOffServing(line!, i)}>
              <svg width="18" height="18" viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12h14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" /></svg>
            </button>
          </div>
        {:else}
        <div class="serving" class:serving--open={open}>
          <button type="button" class="shead" aria-expanded={open} onclick={() => (expanded = open ? null : i)}>
            <span class="sl">Serving {i + 1}</span>
            {#if members.length === 0}
              <span class="sn sn--empty">Choose</span>
            {:else}
              <span class="sn">{members.map(nameOf).join(', ')}</span>
            {/if}
          </button>
          {#if open}
            <div class="chips">
              {#each people as p (p.userId)}
                {@const on = members.includes(p.userId)}
                <button
                  type="button"
                  class="chip chip--pick"
                  class:chip--picked={on}
                  aria-pressed={on}
                  onclick={() => toggle(i, p.userId)}
                >
                  <Avatar name={p.name} me={p.userId === meId} />{p.userId === meId ? 'You' : p.name}
                </button>
              {/each}
              <button type="button" class="chip chip--pick add" onclick={() => (picking = { line: line!, index: i })}>
                <Icon name="plus" size={16} />Add someone
              </button>
            </div>
          {/if}
        </div>
        {/if}
      {/each}
      {#if over}
        <span class="or">Or</span>
        <button type="button" class="restore" aria-busy={store.busy} onclick={() => store.restoreServingQuantity(line!)}>
          Make it {line.assigned} servings again
          <small>{money(Math.round(line.lineTotalSubunits / line.assigned), store.currency)} each</small>
        </button>
      {/if}
    </div>

    {#if store.error}
      <ErrorBanner message={store.error} onretry={store.failedSave ? () => store.retrySave() : null} />
    {/if}

    {#if store.repairUndo}
      <div class="repair-toast" role="status">{store.repairUndo.message}<button onclick={() => store.undoRepair()}>Undo</button></div>
    {/if}
    <button type="button" class="btn" onclick={onclose}>Done</button>
    </div>
  </Sheet>
{/if}

{#if picking}
  <AddSomeoneSheet {store} line={picking.line} index={picking.index} onclose={() => (picking = null)} />
{/if}

<style>
  .warning { display:flex; align-items:center; gap:8px; padding:8px; margin-bottom:12px; border-radius:9px; background:var(--amber-tint); color:var(--ink); font-size:14px; }
  .warning span { color:var(--amber); }
  .repair-row { display:flex; align-items:center; gap:6px; padding:6px 8px 6px 12px; }
  .repair-label { font-size:14px; font-weight:600; white-space:nowrap; }
  .repair-people { flex:1; min-width:0; display:flex; align-items:center; justify-content:flex-end; gap:3px; font-size:13px; font-weight:600; }
  .off { flex:none; width:40px; height:40px; border:1px solid var(--border); border-radius:50%; display:grid; place-items:center; background:var(--page); color:var(--ink-2); cursor:pointer; }
  .restore { text-align:left; border:1px solid var(--border); border-radius:12px; padding:12px; background:var(--page); color:var(--blue); font:inherit; font-weight:600; cursor:pointer; }
  .restore small { display:block; color:var(--ink-3); font-weight:400; }
  .or { color:var(--ink-2); font-size:13px; font-weight:600; }
  .chips .chip { min-height: 44px; font-size: 16px; }
  .chips .add { border: 1px dashed var(--blue); color: var(--ink); background: var(--surface); gap: 6px; }
  .repair-toast { display:flex; align-items:center; justify-content:space-between; gap:8px; background:var(--ink); color:var(--page); padding:10px 14px; border-radius:12px; margin-bottom:10px; }
  .repair-toast button { background:none; border:0; color:inherit; font:inherit; font-weight:700; cursor:pointer; padding:6px; }

  .stats {
    display: flex;
    gap: 8px;
  }
  .stat {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 1px;
    padding: 10px 0;
    border-radius: 12px;
    background: var(--surface);
  }
  .stat b {
    font-size: 17px;
    font-weight: 700;
    color: var(--ink);
  }
  .stat span {
    font-size: 10.5px;
    color: var(--ink-3);
  }
  .head {
    margin: 16px 0 10px;
  }
  .h {
    font-size: 15px;
    font-weight: 700;
    color: var(--ink);
  }
  .s {
    margin-top: 2px;
    font-size: 12.5px;
    font-weight: 600;
    color: var(--ink-3);
  }
  .s--warn {
    color: var(--amber);
  }
  .servings {
    display: flex;
    flex-direction: column;
    gap: 8px;
    margin-bottom: 16px;
  }
  .serving {
    border: 1px solid var(--border);
    border-radius: 12px;
    background: var(--page);
  }
  .serving--open {
    background: var(--surface);
    border-color: var(--blue-tint-2);
    padding-bottom: 12px;
  }
  .serving .chips {
    margin: 0;
    padding: 0 12px;
    gap: 7px;
  }
  .shead {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 100%;
    min-height: 44px;
    padding: 12px;
    background: none;
    border: none;
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .sl {
    flex: 0 0 55%;
    font-size: 14px;
    font-weight: 600;
    color: var(--ink);
  }
  .sn {
    flex: 1;
    min-width: 0;
    text-align: right;
    font-size: 13px;
    font-weight: 600;
    color: var(--blue);
    overflow: hidden;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }
  .sn--empty {
    font-size: 14px;
  }
</style>
