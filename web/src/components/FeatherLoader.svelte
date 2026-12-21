<script module lang="ts">
  /** Set once the first loader is done: from then on the guest is inside the site. */
  let opened = false;
</script>

<script lang="ts">
  /**
   * The whole-page loader for a link the guest just opened: the app icon with its feather drawing in
   * and filling. It replaces a bare spinner because this is the guest's first sight of Evenly.
   *
   * Only that first sight (owner, 2026-12-18): every later wait is moving around inside the site, so it shows
   * nothing for a moment and then a small spinner.
   */
  import { onDestroy } from 'svelte';
  import { FEATHER_PATH } from '../lib/feather.ts';

  const { label }: { label: string } = $props();

  const quiet = opened;
  onDestroy(() => (opened = true));
</script>

<div class="page">
  {#if quiet}
    <div class="fl fl--quiet" role="status" aria-label={label}><span class="spin"></span></div>
  {:else}
  <div class="fl" role="status" aria-live="polite">
    <div class="fl-badge">
      <svg viewBox="0 0 100 100" aria-hidden="true"><path d={FEATHER_PATH} pathLength="100" /></svg>
    </div>
    <p class="sub">{label}</p>
  </div>
  {/if}
</div>

<style>
  .fl {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 18px;
    padding-bottom: 60px;
  }
  .fl--quiet {
    animation: fl-late 0.2s 0.35s both;
  }
  .fl--quiet .spin {
    width: 24px;
    height: 24px;
  }
  @keyframes fl-late {
    from { opacity: 0; }
  }
  .fl-badge {
    width: 88px;
    height: 88px;
    border-radius: 24px;
    /* The launch/logo blue, not the UI blue (AGENTS.md §4.8): this is the app icon. */
    background: #3762e3;
    display: grid;
    place-items: center;
    animation: fl-breathe 2.4s ease-in-out infinite;
  }
  svg {
    width: 54px;
    height: 54px;
  }
  path {
    fill: #fff;
    fill-opacity: 0;
    stroke: #fff;
    stroke-width: 1.6;
    stroke-dasharray: 100;
    stroke-dashoffset: 100;
    animation: fl-draw 2.4s ease-in-out infinite;
  }
  @keyframes fl-draw {
    0% { stroke-dashoffset: 100; fill-opacity: 0; }
    50% { stroke-dashoffset: 0; fill-opacity: 0; }
    70% { fill-opacity: 1; }
    88% { fill-opacity: 1; stroke-dashoffset: 0; }
    100% { fill-opacity: 0; stroke-dashoffset: -100; }
  }
  @keyframes fl-breathe {
    0%, 100% { transform: scale(1); box-shadow: 0 0 0 0 rgba(55, 98, 227, 0.35); }
    50% { transform: scale(1.04); box-shadow: 0 0 0 16px rgba(55, 98, 227, 0); }
  }
  @media (prefers-reduced-motion: reduce) {
    .fl-badge, path { animation: none; }
    path { fill-opacity: 1; stroke-dashoffset: 0; }
  }
</style>
