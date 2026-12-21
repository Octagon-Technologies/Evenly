<script lang="ts">
  /**
   * The route table: the claim flow (spec §3.1, one URL `/b/:token` and a phase the store decides)
   * plus the marketing site that now lives alongside it — home, privacy, terms. `resolveRoute` picks
   * between them from `window.location`, and again when a page opens another in place (`lib/navigate.ts`);
   * a bill token always wins, so a malformed claim link never lands on the marketing home page believing
   * it's a fresh visit.
   */
  import ClaimFlow from './screens/ClaimFlow.svelte';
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
  import { onNavigate } from './lib/navigate.ts';

  let route = $state.raw(resolveRoute());
  onNavigate((path) => (route = resolveRoute({ pathname: path, search: '' })));

  // Title, description, canonical and `robots` all live in `seo.ts`'s one table — including the
  // `noindex` the claim route needs, which is why this is applied for every route and not just the
  // marketing ones.
  $effect(() => applySeo(route.kind === 'help-article' ? `help:${route.slug}` : route.kind));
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
  {#key route.token}<Join token={route.token} />{/key}
{:else if route.kind === 'admin'}
  <AdminPlaceholder />
{:else}
  <div class="claim-shell">
    <ClaimFlow {store} />
  </div>
{/if}
