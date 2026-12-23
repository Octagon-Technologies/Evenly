<script lang="ts">
  import Feather from './Feather.svelte';
  import ViewAs from './ViewAs.svelte';
  const { name, onchange }: { name?: string | null; onchange: () => void } = $props();
</script>

<header class="identity-bar">
  <span class="wordmark" aria-label="Evenly"><Feather size={24} /><span>Evenly</span></span>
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
  .wordmark { flex: none; display: flex; align-items: center; gap: 4px; color: #3762e3; }
  .wordmark span { font-size: 20px; font-weight: 700; letter-spacing: -1px; }
  @media (max-width: 359px) { .wordmark span { display: none; } }
</style>
