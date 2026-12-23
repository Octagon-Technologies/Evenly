<script lang="ts">
  import Avatar from './Avatar.svelte';
  const { name, onkeep }: { name: string; onkeep: () => void } = $props();
</script>
<div class="keep">
  <Avatar {name} me size="sm" />
  <span>Viewing as <b>{name}</b></span>
  <button type="button" onclick={onkeep}>Keep {name.split(' ')[0]}</button>
</div>
<style>
  .keep { display: flex; align-items: center; gap: 8px; padding: 8px 12px; background: var(--blue-tint); color: var(--ink); font-size: 1rem; }
  .keep span { flex: 1; min-width: 0; overflow-wrap: anywhere; }
  button { min-height: 44px; padding: 6px 12px; border: 0; border-radius: 10px; background: var(--page); color: var(--blue); font: inherit; font-weight: 600; cursor: pointer; }
</style>
