<script lang="ts">
  /**
   * A bill's claim flow pushed over the page it was opened from, which stays mounted underneath: Back is instant
   * and lands where the guest left off. The caller makes the store and says who the guest is.
   */
  import { onMount } from 'svelte';
  import ClaimFlow from './ClaimFlow.svelte';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  interface Props {
    store: ClaimStore;
    onclose: () => void;
    /** What to tell the guest about a pick that never saved, once the layer is gone. */
    onproblem: (message: string) => void;
  }

  const { store, onclose, onproblem }: Props = $props();

  let panel = $state<HTMLDivElement | null>(null);

  onMount(() => {
    panel?.focus();
    return () =>
      void store.leave().then((problem) => {
        if (problem) onproblem(problem);
      });
  });
</script>

<div class="cl" role="dialog" aria-modal="true" aria-label={store.header?.title ?? 'Bill'} tabindex="-1" bind:this={panel}>
  <ClaimFlow {store} {onclose} />
</div>

<style>
  /* The same push as `Screen.svelte`. */
  .cl {
    position: fixed;
    inset: 0;
    z-index: 15;
    max-width: 480px;
    margin: 0 auto;
    background: var(--page);
    display: flex;
    flex-direction: column;
    animation: push 0.2s ease-out;
  }
  .cl:focus {
    outline: none;
  }
  @keyframes push {
    from {
      transform: translateX(24px);
      opacity: 0;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .cl {
      animation: none;
    }
  }
</style>
