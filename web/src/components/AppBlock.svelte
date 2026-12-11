<script lang="ts">
  /**
   * The app block under the names on "Who are you?" (web/AGENTS.md, the app prompt rule).
   *
   * With `openHref` (a deep link the app handles, `splitevenly://j/<token>` or `splitevenly://s/<token>`) the button opens
   * the app and the store sits under it for anyone without it. Without one (a group's `/b/` link, which the app does
   * not open on purpose) there is no way into the app, so it pitches the app instead ("Have Evenly?" over a store button contradicts itself).
   */
  import Feather from './Feather.svelte';
  import { PRE_LAUNCH, storeUrl } from '../lib/format.ts';

  interface Props {
    benefit: string;
    openHref?: string;
  }

  const { benefit, openHref }: Props = $props();

  const storeName = $derived.by(() => {
    const ua = typeof navigator === 'undefined' ? '' : navigator.userAgent;
    if (/Android/i.test(ua)) return 'Google Play';
    return 'the App Store';
  });
  const getLabel = $derived(PRE_LAUNCH ? 'Get early access' : `Get it on ${storeName}`);
</script>

<div class="appblk">
  <div class="appblk-top">
    <span class="appblk-ic"><Feather size={26} /></span>
    <div>
      <div class="appblk-t">{openHref ? 'Have Evenly?' : 'Get Evenly on your phone'}</div>
      <div class="appblk-s">{benefit}</div>
    </div>
  </div>
  {#if openHref}
    <a class="btn btn--tonal" href={openHref}>Open in Evenly</a>
    <p class="appblk-store">
      New here? <a href={storeUrl()} rel="noopener noreferrer">{PRE_LAUNCH ? 'Get early access' : `Get it on ${storeName}`}</a>
    </p>
  {:else}
    <a class="btn btn--tonal" href={storeUrl()} rel="noopener noreferrer">{getLabel}</a>
  {/if}
</div>

<style>
  .appblk {
    margin-top: 28px;
    padding: 16px;
    border: 1px solid var(--border);
    border-radius: 18px;
    background: var(--surface);
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .appblk-top {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .appblk-ic {
    flex: none;
    width: 44px;
    height: 44px;
    border-radius: 11px;
    background: #3762e3;
    color: #fff;
    display: grid;
    place-items: center;
  }
  .appblk-t {
    font-size: 15px;
    font-weight: 600;
  }
  .appblk-s {
    font-size: 13px;
    color: var(--ink-2);
    margin-top: 1px;
  }
  .appblk .btn {
    text-decoration: none;
  }
  .appblk-store {
    text-align: center;
    font-size: 13px;
    color: var(--ink-2);
  }
  .appblk-store a {
    color: var(--blue);
    font-weight: 600;
    text-decoration: none;
  }
</style>
