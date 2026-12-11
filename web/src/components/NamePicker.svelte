<script lang="ts">
  /**
   * "Who are you?" as a grid of name tiles, shared by the bill link (`PickName`) and the invite page
   * (`JoinPick`). One tap picks: there is no "That's me" step, and a wrong tap is undone from the
   * "Viewing as" pill on the next screen.
   *
   * Each person's recent expenses are collapsed behind one toggle, titles only. Names alone answer "which one
   * is me?" almost always; the expenses are for the rare look-alike name (spec §2.3), and reading them
   * on every tile was more strain than help. A quick split has none to show: it is one bill, the same
   * for everyone.
   */
  import Avatar from './Avatar.svelte';
  import Icon from './Icon.svelte';
  import type { Candidate } from '../lib/api.ts';

  interface Props {
    candidates: Candidate[];
    /** False on a quick split, where every candidate's only expense is this bill. */
    withEvidence: boolean;
    onpick: (userId: string) => Promise<unknown>;
    onnew: () => void;
  }

  const { candidates, withEvidence, onpick, onnew }: Props = $props();

  let picking = $state<string | null>(null);
  let showEvidence = $state(false);
  const hasEvidence = $derived(withEvidence && candidates.some((c) => c.evidence.length > 0));

  async function pick(userId: string) {
    if (picking) return;
    picking = userId;
    try {
      await onpick(userId);
    } finally {
      picking = null;
    }
  }
</script>

<div class="np-grid">
  {#each candidates as candidate (candidate.userId)}
    <button
      type="button"
      class="np-tile"
      class:np-busy={picking === candidate.userId}
      aria-busy={picking === candidate.userId}
      disabled={picking !== null && picking !== candidate.userId}
      onclick={() => pick(candidate.userId)}
    >
      <span class="np-av"><Avatar name={candidate.name} size="lg" tint /></span>
      <span class="np-name">{candidate.name}</span>
      {#if hasEvidence && showEvidence}
        <span class="np-ev">
          {candidate.evidence.length > 0 ? candidate.evidence.map((e) => e.title).join(', ') : 'No expenses yet'}
        </span>
      {/if}
    </button>
  {/each}
  <button type="button" class="np-tile np-new" disabled={picking !== null} onclick={onnew}>
    <span class="np-plus"><Icon name="plus" size={26} /></span>
    <span class="np-name">Not on the list</span>
  </button>
</div>

{#if hasEvidence}
  <button type="button" class="np-toggle" aria-expanded={showEvidence} onclick={() => (showEvidence = !showEvidence)}>
    {showEvidence ? "Hide everyone's expenses" : "Not sure? Show each person's expenses"}
    <span class="np-chev" class:np-chev--up={showEvidence}><Icon name="chevD" size={16} /></span>
  </button>
{/if}

<style>
  .np-grid {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 10px;
    margin-top: 12px;
  }
  .np-tile {
    min-width: 0;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 10px;
    padding: 18px 10px 16px;
    border: 1px solid var(--border);
    border-radius: 20px;
    background: var(--page);
    font: inherit;
    color: var(--ink);
    text-align: center;
    cursor: pointer;
    transition: transform 0.12s, background 0.12s, border-color 0.12s;
  }
  .np-tile:active:not(:disabled) {
    transform: scale(0.97);
    background: var(--blue-tint);
    border-color: var(--blue-tint-2);
  }
  .np-tile:disabled:not(.np-busy) {
    opacity: 0.5;
  }
  .np-busy {
    border-color: var(--blue);
    background: var(--blue-tint);
  }
  .np-av {
    position: relative;
    display: flex;
  }
  .np-busy .np-av::after {
    content: '';
    position: absolute;
    inset: -4px;
    border-radius: 50%;
    border: 2.5px solid var(--blue);
    border-right-color: transparent;
    animation: np-spin 0.7s linear infinite;
  }
  @keyframes np-spin {
    to {
      transform: rotate(360deg);
    }
  }
  .np-name {
    max-width: 100%;
    font-size: 17px;
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .np-ev {
    margin-top: -6px;
    font-size: 12px;
    line-height: 1.35;
    color: var(--ink-2);
  }
  .np-new {
    border: 1.5px dashed var(--border-strong);
    background: transparent;
  }
  .np-new .np-name {
    font-size: 15px;
    color: var(--blue);
  }
  .np-plus {
    width: 56px;
    height: 56px;
    border-radius: 50%;
    background: var(--blue-tint);
    color: var(--blue);
    display: grid;
    place-items: center;
  }
  .np-toggle {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    min-height: 44px;
    margin: 8px auto 0;
    padding: 0 8px;
    border: 0;
    background: none;
    font: 500 14px var(--font);
    color: var(--blue);
    cursor: pointer;
  }
  .np-chev {
    display: flex;
    transition: transform 0.2s;
  }
  .np-chev--up {
    transform: rotate(180deg);
  }
</style>
