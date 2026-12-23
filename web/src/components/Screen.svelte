<script lang="ts">
  /**
   * A full screen pushed over the current one, with the app's `EvTopBar`: a back (or close) button, a
   * title and an optional subtitle. Used where the app navigates to a screen rather than opening a
   * sheet (expense detail, add/edit expense). Escape goes back.
   */
  import type { Snippet } from 'svelte';
  import Icon from './Icon.svelte';
  import { openBackLayer } from '../lib/back.ts';

  interface Props {
    title: string;
    subtitle?: string;
    /** 'none' for a screen that is the whole page (a one-time bill opened from its link): nothing to go back to. */
    nav?: 'back' | 'close' | 'none';
    onback: () => void;
    children: Snippet;
    /** A docked bar under the scroll area (a Save button), above the home indicator. */
    dock?: Snippet;
    /** The top bar's trailing action, as the app's add-expense Save. */
    action?: Snippet;
    header?: Snippet;
  }

  const { title, subtitle, nav = 'back', onback, children, dock, action, header }: Props = $props();

  let panel = $state<HTMLDivElement | null>(null);
  $effect(() => {
    panel?.focus();
  });

  // The phone's Back goes back a screen, as in the app. A whole-page screen has nothing to go back to.
  $effect(() => (nav === 'none' ? undefined : openBackLayer(() => onback())));

  function onkeydown(event: KeyboardEvent) {
    if (event.key === 'Escape' && nav !== 'none') {
      event.stopPropagation();
      onback();
    }
  }
</script>

<svelte:window on:keydown={onkeydown} />

<div class="screen" role="dialog" aria-modal="true" aria-label={title} tabindex="-1" bind:this={panel}>
  {#if header}{@render header()}{/if}
  <header class="topbar" class:topbar--bare={nav === 'none'}>
    {#if nav !== 'none'}
      <button type="button" class="tb-nav" aria-label={nav === 'back' ? 'Back' : 'Close'} onclick={onback}>
        <Icon name={nav === 'back' ? 'back' : 'close'} size={24} />
      </button>
    {/if}
    <div class="tb-titles">
      <div class="tb-title">{title}</div>
      {#if subtitle}<div class="tb-sub">{subtitle}</div>{/if}
    </div>
    {#if action}<div class="tb-action">{@render action()}</div>{/if}
  </header>
  <div class="screen-scroll">
    {@render children()}
  </div>
  {#if dock}
    <div class="screen-dock">{@render dock()}</div>
  {/if}
</div>

<style>
  /* No nav button: the title takes the 16px page inset the button would have filled. */
  .topbar--bare {
    padding-left: 16px;
  }
  .tb-action {
    flex: none;
    margin-left: auto;
  }
  .screen {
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
  .screen:focus {
    outline: none;
  }
  @keyframes push {
    from {
      transform: translateX(24px);
      opacity: 0;
    }
  }
  .screen-scroll {
    flex: 1;
    overflow-y: auto;
    padding: 16px 16px calc(24px + env(safe-area-inset-bottom));
  }
  .screen-dock {
    flex: none;
    padding: 12px 16px calc(12px + env(safe-area-inset-bottom));
    border-top: 1px solid var(--border);
    background: var(--page);
  }
</style>
