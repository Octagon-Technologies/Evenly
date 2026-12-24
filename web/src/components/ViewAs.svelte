<script lang="ts">
  import Icon from './Icon.svelte';
  import Avatar from './Avatar.svelte';
  const { name, onclick }: { name: string; onclick: () => void } = $props();
</script>

<button type="button" class="viewas" aria-label={`Viewing as ${name}. Change name`} {onclick}>
  <Avatar {name} me size="sm" />
  <span class="viewas-t">
    <span class="viewas-k">Viewing as</span>
    <span class="viewas-n">{name}</span>
  </span>
  <Icon name="chevD" size={20} />
</button>

<style>
  .viewas {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 6px;
    min-height: 48px;
    padding: 4px 14px 4px 6px;
    border: 1.5px solid var(--border-strong);
    border-radius: 999px;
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
</style>
