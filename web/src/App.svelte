<script lang="ts">
  /**
   * The route table: the claim flow (spec §3.1, one URL `/b/:token` and a phase the store decides)
   * plus the marketing site that now lives alongside it — home, privacy, terms. `resolveRoute` picks
   * between them once, from `window.location`; a bill token always wins, so a malformed claim link
   * never lands on the marketing home page believing it's a fresh visit.
   */
  import PickName from './screens/PickName.svelte';
  import FeatherLoader from './components/FeatherLoader.svelte';
  import NameEntry from './screens/NameEntry.svelte';
  import WelcomeBack from './screens/WelcomeBack.svelte';
  import ClaimList from './screens/ClaimList.svelte';
  import Summary from './screens/Summary.svelte';
  import OneTimeBill from './screens/OneTimeBill.svelte';
  import Expired from './screens/Expired.svelte';
  import Gone from './screens/Gone.svelte';
  import Home from './marketing/Home.svelte';
  import Privacy from './marketing/Privacy.svelte';
  import Terms from './marketing/Terms.svelte';
  import DeleteAccount from './marketing/DeleteAccount.svelte';
  import Support from './marketing/Support.svelte';
  import HelpIndex from './marketing/HelpIndex.svelte';
  import HelpArticle from './marketing/HelpArticle.svelte';
  import Waitlist from './marketing/Waitlist.svelte';
  import Join from './marketing/Join.svelte';
  import AdminPlaceholder from './marketing/AdminPlaceholder.svelte';
  import { store } from './lib/store.svelte.ts';
  import { resolveRoute } from './lib/router.ts';
  import { applySeo } from './lib/seo.ts';
  import { articleBySlug } from './lib/help.ts';
  import { onMount } from 'svelte';
  import { openBackLayer } from './lib/back.ts';

  const route = resolveRoute();

  // Title, description, canonical and `robots` all live in `seo.ts`'s one table — including the
  // `noindex` the claim route needs, which is why this is applied for every route and not just the
  // marketing ones.
  onMount(() => applySeo(route.kind === 'help-article' ? `help:${route.slug}` : route.kind));

  // The phone's Back walks the claim flow backwards, one step per press, as the app's back stack does:
  // summary → claim list → welcome back (if that led in) → "Who are you?". Each step past "Who are you?"
  // owns one history entry (`lib/back.ts`), so Back leaves the site only from there.
  const isBill = route.kind === 'bill';
  // Typing a name over the list is one layer over it, like the invite page's. Declared
  // first: effects run in order, so its entry is given back before the claim list's is taken, and reused.
  const typingOverList = $derived(isBill && store.phase === 'name_entry' && store.candidates.length > 0);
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
    isBill &&
      (store.phase === 'welcome_back' ||
        ((store.phase === 'claiming' || store.phase === 'summary') && store.claimEntry === 'welcome_back')),
  );
  $effect(() => (welcomeRoot ? openBackLayer(() => void store.release()) : undefined));
  // Reached from the group page's "Pick items": no layer, so Back is the browser's own and returns to the
  // group with the name kept. Letting go of it here would sign the group page out too (one session).
  const pastWho = $derived(
    isBill && (store.phase === 'claiming' || store.phase === 'summary') && store.claimEntry !== 'group',
  );
  $effect(() => {
    if (!pastWho) return;
    // Back to "Who are you?" lets go of the name, as "Viewing as" does: the list only offers unclaimed names.
    return openBackLayer(() => (store.claimEntry === 'welcome_back' ? store.backToWelcome() : void store.release()));
  });
  const inSummary = $derived(isBill && store.phase === 'summary' && !store.sharesOnly);
  $effect(() => (inSummary ? openBackLayer(() => store.backToClaiming()) : undefined));
</script>

{#if route.kind === 'home'}
  <Home />
{:else if route.kind === 'privacy'}
  <Privacy />
{:else if route.kind === 'terms'}
  <Terms />
{:else if route.kind === 'delete-account'}
  <DeleteAccount />
{:else if route.kind === 'support'}
  <Support />
{:else if route.kind === 'help'}
  <HelpIndex />
{:else if route.kind === 'help-article'}
  <HelpArticle article={articleBySlug(route.slug)!} />
{:else if route.kind === 'waitlist'}
  <Waitlist />
{:else if route.kind === 'join'}
  <Join token={route.token} />
{:else if route.kind === 'admin'}
  <AdminPlaceholder />
{:else}
  <div class="claim-shell">
    {#if store.phase === 'loading'}
      <FeatherLoader label="Opening the bill…" />
    {:else if store.phase === 'pick_name'}
      <PickName {store} />
    {:else if store.phase === 'name_entry'}
      <NameEntry {store} />
    {:else if store.phase === 'welcome_back'}
      <WelcomeBack {store} />
    {:else if (store.phase === 'claiming' || store.phase === 'summary') && store.sharesOnly && store.sessionToken}
      <!-- Keyed on the session so "Not you?" builds a fresh page for whoever picks a name next. -->
      {#key store.sessionToken}<OneTimeBill claim={store} />{/key}
    {:else if store.phase === 'claiming' && store.sharesOnly}
      <Summary {store} />
    {:else if store.phase === 'claiming'}
      <ClaimList {store} />
    {:else if store.phase === 'summary'}
      <Summary {store} />
    {:else if store.phase === 'expired'}
      <Expired {store} />
    {:else if store.phase === 'claimed_elsewhere'}
      <Gone reason="claimed_elsewhere" name={store.identity?.name} />
    {:else}
      <Gone reason={store.phase === 'no_token' ? 'no_token' : 'gone'} />
    {/if}
  </div>
{/if}
