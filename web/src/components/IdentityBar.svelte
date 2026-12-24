<script lang="ts">
  import Feather from './Feather.svelte';
  import ViewAs from './ViewAs.svelte';
  const { name, onchange, onhome }: { name?: string | null; onchange: () => void; onhome: () => void } = $props();
</script>

<header class="identity-bar">
  <button type="button" class="wordmark" aria-label="Evenly home" onclick={onhome}><Feather size={24} /><span>Evenly</span></button>
  {#if name}<ViewAs {name} onclick={onchange} />{/if}
</header>

<style>
  .identity-bar {
    flex: none;
    display: flex;
    align-items: center;
    gap: 10px;
    min-height: 60px;
    padding: 6px 12px;
    background: var(--page);
    border-bottom: 1px solid var(--border);
  }
  .wordmark { border: 0; background: none; padding: 0; min-height: 44px; cursor: pointer; font: inherit; flex: none; display: flex; align-items: center; gap: 4px; color: #3762e3; }
  .wordmark span { font-size: 20px; font-weight: 700; letter-spacing: -1px; }
  @media (max-width: 359px) { .wordmark span { display: none; } }
</style>
