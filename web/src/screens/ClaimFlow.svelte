<script lang="ts">
  /**
   * The claim flow for one bill: whichever screen the store's phase calls for, and the phone's Back through them.
   * It is the whole page on a `/b/` or `/s/` link, and with [onclose] a layer over the page it was opened from.
   */
  import PickName from './PickName.svelte';
  import NameEntry from './NameEntry.svelte';
  import WelcomeBack from './WelcomeBack.svelte';
  import ClaimList from './ClaimList.svelte';
  import Summary from './Summary.svelte';
  import OneTimeBill from './OneTimeBill.svelte';
  import Expired from './Expired.svelte';
  import Gone from './Gone.svelte';
  import FeatherLoader from '../components/FeatherLoader.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import { openBackLayer } from '../lib/back.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store, onclose }: { store: ClaimStore; onclose?: () => void } = $props();

  // Opened over another page: Back from the flow's first screen closes it. Declared first, so it sits under
  // every step below.
  $effect(() => (onclose ? openBackLayer(() => onclose()) : undefined));

  // The phone's Back walks the claim flow backwards, one step per press, as the app's back stack does:
  // summary → claim list → welcome back (if that led in) → "Who are you?". Each step past "Who are you?"
  // owns one history entry (`lib/back.ts`), so Back leaves the site only from there.
  // Typing a name over the list is one layer over it, like the invite page's. Declared
  // first: effects run in order, so its entry is given back before the claim list's is taken, and reused.
  const basePhase = $derived(store.switchingFrom ?? store.phase);
  const typingOverList = $derived(!store.switchingFrom && store.phase === 'name_entry' && store.candidates.length > 0);
  $effect(() =>
    typingOverList
      ? openBackLayer(() => {
          if (store.phase === 'name_entry') store.phase = 'pick_name';
        })
      : undefined,
  );
  // Welcome back is one step past "Who are you?", the bill link's root: Back lets go of the name and shows
  // the list, and only Back from there leaves the site (owner, 2026-12-13). The entry stays while the
  // claim list it led to is open, so it is declared before the claim list's.
  const welcomeRoot = $derived(
    basePhase === 'welcome_back' ||
      ((basePhase === 'claiming' || basePhase === 'summary') && store.claimEntry === 'welcome_back'),
  );
  $effect(() => (welcomeRoot ? openBackLayer(() => void store.release()) : undefined));
  // Opened by someone the site already knows (the group page's "Pick items"): no layer of its own, so Back
  // returns there with the name kept. Letting go of it here would sign the group page out too (one session).
  const pastWho = $derived(
    (basePhase === 'claiming' || basePhase === 'summary') && store.claimEntry !== 'group',
  );
  $effect(() => {
    if (!pastWho) return;
    // Back to "Who are you?" lets go of the name, as "Viewing as" does: the list only offers unclaimed names.
    return openBackLayer(() => (store.claimEntry === 'welcome_back' ? store.backToWelcome() : void store.release()));
  });
  const inSummary = $derived(basePhase === 'summary' && !store.sharesOnly);
  $effect(() => (inSummary ? openBackLayer(() => store.backToClaiming()) : undefined));
  $effect(() => (store.switchingFrom ? openBackLayer(() => store.keepName()) : undefined));
  $effect(() => (store.switchingFrom && store.phase === 'name_entry'
    ? openBackLayer(() => { store.phase = 'pick_name'; }) : undefined));
</script>

<div class="claim-underlay" inert={!!store.switchingFrom}>
{#if basePhase === 'loading' && store.error}
  <div class="page">
    <div class="scroll"><ErrorBanner message="Couldn't open the bill. Check your connection and try again." onretry={() => store.resolve()} /></div>
  </div>
{:else if basePhase === 'loading'}
  <FeatherLoader label="Opening the bill…" />
{:else if basePhase === 'pick_name'}
  <PickName {store} />
{:else if basePhase === 'name_entry'}
  <NameEntry {store} />
{:else if basePhase === 'welcome_back'}
  <WelcomeBack {store} />
{:else if (basePhase === 'claiming' || basePhase === 'summary') && store.sharesOnly && store.sessionToken}
  <!-- Keyed on the session so "Not you?" builds a fresh page for whoever picks a name next. -->
  {#key store.sessionToken}<OneTimeBill claim={store} />{/key}
{:else if basePhase === 'claiming' && store.sharesOnly}
  <Summary {store} />
{:else if basePhase === 'claiming'}
  <ClaimList {store} />
{:else if basePhase === 'summary'}
  <Summary {store} />
{:else if basePhase === 'expired'}
  <Expired {store} />
{:else if basePhase === 'claimed_elsewhere'}
  <Gone reason="claimed_elsewhere" name={store.identity?.name} />
{:else}
  <Gone reason={basePhase === 'no_token' ? 'no_token' : 'gone'} />
{/if}

</div>
{#if store.switchingFrom}
  <div class="identity-picker" role="dialog" aria-modal="true" aria-label="Change name">
    {#if store.phase === 'name_entry'}<NameEntry {store} />{:else}<PickName {store} />{/if}
  </div>
{/if}
<style>
  .claim-underlay { flex: 1; min-height: 0; display: flex; flex-direction: column; }
  .identity-picker { position: fixed; inset: 0; z-index: 25; max-width: 480px; margin: auto; display: flex; flex-direction: column; background: var(--page); }
</style>
