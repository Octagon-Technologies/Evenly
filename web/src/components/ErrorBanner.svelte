<script lang="ts">
  /**
   * A failed write shows a retry, never a silent success (spec §6): a guest who walks away believing a
   * claim landed is worse than a spinner. Serving taps show before the server answers, so when one is
   * refused this is also what says the line was put back (store.svelte.ts `setServings`).
   */
  interface Props {
    message: string;
    onretry?: (() => void) | null;
  }

  const { message, onretry = null }: Props = $props();
</script>

<div class="note note--red" role="alert">
  <b>{message}</b>
  {#if onretry}
    <div class="chips" style="margin-top:10px">
      <button type="button" class="chip chip--pick" onclick={onretry}>Try again</button>
    </div>
  {/if}
</div>
