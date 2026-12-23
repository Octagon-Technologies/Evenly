<script lang="ts">
  import Avatar from './Avatar.svelte';
  const { name, onclick }: { name: string; onclick: () => void } = $props();
</script>

<button type="button" class="viewas" aria-label={`Viewing as ${name}. Change name`} {onclick}>
  <Avatar {name} me size="sm" />
  <span class="viewas-t">
    <span class="viewas-k">Viewing as</span>
    <span class="viewas-n">{name}</span>
  </span>
  <span class="change">Change</span>
</button>

<style>
  .viewas {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 6px;
    min-height: 48px;
    padding: 4px 4px 4px 6px;
    border: 1.5px solid var(--border-strong);
    border-radius: 14px;
    background: var(--page);
    color: var(--ink);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .viewas:active { background: var(--blue-tint); }
  .viewas-t { flex: 1; min-width: 0; line-height: 1.15; }
  .viewas-k { display: block; font-size: .8125rem; color: var(--ink-2); }
  .viewas-n { display: block; font-size: 1.0625rem; font-weight: 600; overflow-wrap: anywhere; }
  .change {
    flex: none;
    display: grid;
    place-items: center;
    min-height: 38px;
    padding: 0 10px;
    border-radius: 10px;
    background: var(--blue-tint);
    color: var(--blue);
    font-size: .9375rem;
    font-weight: 600;
  }
</style>
