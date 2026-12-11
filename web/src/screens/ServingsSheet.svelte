<script lang="ts">
  /**
   * `ServingsSheet` (ui/screen/bill/BillServingsSheet.kt): one card per serving of a multi-serving line,
   * each assignable to anyone on the bill. Every tap writes the whole line at once
   * (`set_web_item_servings`), the app's live-commit pattern, so there is no separate confirm step. A tap
   * redraws at once and saves behind it (store.svelte.ts `setServings`).
   * Leads with servings, cost each and the line total, so opening an item is also how you inspect it.
   */
  import Sheet from '../components/Sheet.svelte';
  import Avatar from '../components/Avatar.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import SaveStatus from '../components/SaveStatus.svelte';
  import { money } from '../lib/format.ts';
  import type { LineView } from '../lib/lines.ts';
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
  let expanded = $state<number | null>(null);

  const perUnit = $derived(line && line.quantity > 0 ? Math.round(line.lineTotalSubunits / line.quantity) : 0);
  const assignedCount = $derived(line ? line.slots.filter((s) => s.length > 0).length : 0);

  function nameOf(userId: string): string {
    if (userId === meId) return 'You';
    return people.find((p) => p.userId === userId)?.name ?? 'Someone';
  }

  function toggle(index: number, userId: string) {
    if (!line) return;
    const slots = line.slots.map((s) => [...s]);
    slots[index] = slots[index].includes(userId) ? slots[index].filter((u) => u !== userId) : [...slots[index], userId];
    store.setServings(line.itemId, slots);
  }
</script>

{#if line}
  <Sheet title={line.label} {onclose}>
    <div class="stats">
      <div class="stat"><b>{line.quantity}</b><span>servings</span></div>
      <div class="stat"><b class="mono">{money(perUnit, store.currency)}</b><span>each</span></div>
      <div class="stat"><b class="mono">{money(line.lineTotalSubunits, store.currency)}</b><span>total</span></div>
    </div>

    <div class="head">
      <div class="h">Tap a name for each serving</div>
      <div class="s" class:s--warn={assignedCount < line.quantity}>
        {assignedCount < line.quantity ? `${assignedCount} of ${line.quantity} assigned` : `All ${line.quantity} assigned`}<SaveStatus
          saving={store.saving}
        />
      </div>
    </div>

    <div class="servings">
      {#each line.slots as members, i (i)}
        {@const open = expanded === i}
        <div class="serving" class:serving--open={open}>
          <button type="button" class="shead" aria-expanded={open} onclick={() => (expanded = open ? null : i)}>
            <span class="sl">Serving {i + 1}</span>
            {#if members.length === 0}
              <span class="sn sn--empty">Tap to assign</span>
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
            </div>
          {/if}
        </div>
      {/each}
    </div>

    {#if store.error}
      <ErrorBanner message={store.error} onretry={store.failedSave ? () => store.retrySave() : null} />
    {/if}

    <button type="button" class="btn" onclick={onclose}>Done</button>
  </Sheet>
{/if}

<style>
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
