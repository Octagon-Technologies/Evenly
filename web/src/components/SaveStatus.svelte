<script lang="ts">
  /**
   * "· Saving…" while serving taps are on their way, then "· Saved" for a moment. A tap redraws at once
   * (store.svelte.ts), so this is the only sign the server has it, and what stops a second tap "to make
   * sure". Inline text, so it never shifts the layout.
   */
  const { saving }: { saving: boolean } = $props();

  let saved = $state(false);
  let was = false;
  let timer: ReturnType<typeof setTimeout> | undefined;

  $effect(() => {
    if (saving) {
      was = true;
      saved = false;
      clearTimeout(timer);
    } else if (was) {
      was = false;
      saved = true;
      timer = setTimeout(() => (saved = false), 1500);
    }
    return () => clearTimeout(timer);
  });
</script>

<span class="save" aria-live="polite">{saving ? ' · Saving…' : saved ? ' · Saved' : ''}</span>

<style>
  .save {
    font-size: 12px;
    font-weight: 500;
    color: var(--ink-3);
    white-space: nowrap;
  }
</style>
