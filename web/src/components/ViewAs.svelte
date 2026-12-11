<script lang="ts">
  /** "Viewing as" pill: who this page thinks you are. The chevron says it can change; tapping goes back to "Who are you?". */
  import Avatar from './Avatar.svelte';
  import Icon from './Icon.svelte';

  const { name, onclick }: { name: string; onclick: () => void } = $props();
</script>

<button type="button" class="viewas" aria-label={`Viewing as ${name}. Change who you are`} {onclick}>
  <Avatar {name} me size="sm" />
  <span class="viewas-t">
    <span class="viewas-k">Viewing as</span>
    <span class="viewas-n">{name}</span>
  </span>
  <Icon name="chevD" size={16} />
</button>

<style>
  /* 44px tall so it is a real tap target. */
  .viewas {
    flex: none;
    display: flex;
    align-items: center;
    gap: 8px;
    max-width: min(48vw, 220px);
    min-height: 44px;
    padding: 4px 10px 4px 5px;
    border: 1px solid var(--border-strong);
    border-radius: 99px;
    background: var(--surface);
    color: var(--ink-2);
    font: inherit;
    cursor: pointer;
  }
  .viewas:active {
    background: var(--blue-tint);
  }
  .viewas-t {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    min-width: 0;
    line-height: 1.15;
  }
  .viewas-k {
    font-size: 11px;
    color: var(--ink-2);
  }
  .viewas-n {
    max-width: 100%;
    font-size: 14px;
    font-weight: 600;
    color: var(--ink);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
</style>
