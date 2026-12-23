<script lang="ts">
  import Avatar from './Avatar.svelte';
  import Icon from './Icon.svelte';
  import type { BillChangeRow } from '../lib/billChanges.ts';
  const { rows, open, ontoggle, onundo, writable, refused = [] }: {
    rows: BillChangeRow[]; open: boolean; ontoggle: () => void; onundo: (id: string) => void; writable: boolean; refused?: string[];
  } = $props();
</script>

{#if rows.length}
  <section class="evcard changes-card" aria-label="Changes to this bill">
    <button class="head" aria-expanded={open} onclick={ontoggle}>
      <div class="head-copy"><b>Changes to this bill</b><span>{rows[0].actor} {rows[0].sentence}</span></div>
      <span class="count">{rows.length}</span><Icon name={open ? 'chevD' : 'chevR'} size={20}/>
    </button>
    {#if open}
      {#each rows as row (row.key)}
        <div class="change">
          <Avatar name={row.actor} />
          <div class="copy"><span class:undone={row.state === 'undone'}><b>{row.actor}</b> {row.sentence}</span>
            {#if row.note || refused.includes(row.editId)}<div class="state">{row.note ?? 'Changed again since'}</div>{/if}
          </div>
          {#if row.canUndo && writable && !refused.includes(row.editId)}
            <button class="link" onclick={() => onundo(row.editId)}>Undo</button>
          {/if}
        </div>
      {/each}
    {/if}
  </section>
{/if}

<style>
  .changes-card { margin-top: 14px; }
  .head { display: flex; width: 100%; align-items: center; text-align: left; gap: 10px; border: 0; background: transparent; padding: 12px; min-height: 64px; font: inherit; color: var(--ink); }
  .head-copy, .copy { flex: 1; min-width: 0; }
  .head-copy { display: grid; gap: 4px; font-size: 16px; }
  .head-copy span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--ink-2); font-size: 15px; }
  .count { color: var(--ink-2); font-weight: 600; font-size: 15px; }
  .change { display: flex; align-items: center; gap: 10px; padding: 10px 12px; border-top: 1px solid var(--border); color: var(--ink); font-size: 16px; }
  .state { font-size: 15px; color: var(--ink-2); }
  .undone { text-decoration: line-through; color: var(--ink-2); }
  .change button { min-height: 44px; }
</style>
