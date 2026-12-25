<script lang="ts">
  /**
   * `/j/:token`, the group invite page: join the group from the link, with no app and no account.
   * Mockup: `design/web-group-join-mockup.html`. State lives in `lib/join.svelte.ts`.
   *
   * Someone with the app installed never sees this page (the link opens the app as a universal link /
   * App Link), so the page is built for the friend without it. "Open in Evenly" stays as the secondary
   * action for the cases where the OS hands the link to the browser anyway (some in-app browsers).
   *
   * The first screen is "Who are you?" itself (`JoinPick`); there is no "You're invited" landing before it
   * (removed 2026-12-12). Its header proves the group is real before asking for anything (emoji, name, who
   * is in it), the same rule as the bill page's header (spec §3.1). After that the page is the whole group
   * (`screens/group/GroupPage.svelte`): balances, every expense, settling, editing and adding.
   */
  import { onMount, untrack } from 'svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import FeatherLoader from '../components/FeatherLoader.svelte';
  import JoinPick from '../screens/join/JoinPick.svelte';
  import JoinName from '../screens/join/JoinName.svelte';
  import { JoinStore } from '../lib/join.svelte.ts';
  import { GroupStore } from '../lib/group.svelte.ts';
  import GroupPage from '../screens/group/GroupPage.svelte';
  import { openBackLayer } from '../lib/back.ts';
  import WebHome from '../screens/home/WebHome.svelte';
  import { rememberLink } from '../lib/session.ts';

  const { token }: { token: string } = $props();
  // The route is resolved once per page load, so the token never changes under this component.
  const store = new JoinStore(untrack(() => token));

  onMount(() => {
    store.load();
    const onFocus = () => {
      if (document.visibilityState === 'visible') void store.refreshCandidates();
    };
    document.addEventListener('visibilitychange', onFocus);
    window.addEventListener('focus', onFocus);
    return () => {
      document.removeEventListener('visibilitychange', onFocus);
      window.removeEventListener('focus', onFocus);
    };
  });

  // Joined from "Who are you?" on this visit: Back returns to it, letting go of the name as "Not you?" does.
  // A returning guest landed on the group itself, so there Back leaves the site. A name typed in the
  // "Add your name" sheet hands the sheet's entry to this one (`openBackLayer` reuses it in the same tick).
  const joinedHere = $derived((store.phase === 'joined' || store.switching) && !store.returning);
  $effect(() => (joinedHere ? openBackLayer(() => void store.forget()) : undefined));

  // A returning guest landed on the group itself; "Your groups" sits one Back beneath it (owner 2026-12-13,
  // `design/web-home-mockup.html`), and Back from there leaves the site. Its row for this group comes back up.
  let showHome = $state(false);
  const homeBeneath = $derived((store.phase === 'joined' || store.switching) && store.returning && !showHome);
  $effect(() => (homeBeneath ? openBackLayer(() => (showHome = true)) : undefined));

  $effect(() => (store.switching ? openBackLayer(() => store.keepName()) : undefined));

  // Once the page knows who this browser is, the invite page IS the group (docs/features/web-group-page.md).
  // Keyed on the name, so "Not you?" followed by a different name starts a fresh group store.
  const hasGroup = $derived(store.phase === 'joined' || store.switching);
  const groupStore = $derived.by(() => {
    if (!hasGroup || !store.me) return null;
    const session = store.sessionToken;
    return session ? new GroupStore(token, session, store.initialView) : null;
  });

  // What this browser last saw of the group, for "Your groups": the unread dot, and the name if it is deleted.
  $effect(() => {
    const view = groupStore?.view;
    if (view?.version != null) rememberLink(token, { version: view.version, name: view.header.groupName, emoji: view.header.emoji });
  });
</script>

<div class="claim-shell">
  {#if store.phase === 'loading'}
    <FeatherLoader label="Opening the invite…" />
  {:else if !store.switching && (store.phase === 'pick_name' || store.phase === 'name_entry')}
    <!-- Typing a name is a sheet over "Who are you?", which opens on its own when no names are left to pick. -->
    <JoinPick {store} />
    {#if store.phase === 'name_entry'}
      <JoinName {store} onclose={() => (store.phase = 'pick_name')} />
    {/if}
  {:else if store.phase === 'joined' && showHome}
    <WebHome currentToken={token} onopencurrent={() => (showHome = false)} />
  {:else if hasGroup && groupStore}
    {#key groupStore}
      <div class="group-underlay" inert={store.switching}>
        {#if store.error && !store.switching}<ErrorBanner message={store.error} />{/if}
        <GroupPage store={groupStore} onhome={() => { store.returning = true; showHome = true; }} onNotMe={() => { if (groupStore.phase === 'gone') void store.forget(); else void store.changeName(groupStore.sessionToken, groupStore.view); }} onIdentityChanged={() => { void store.load(); }} />
      </div>
    {/key}
    {#if store.switching}
      <div class="identity-picker" role="dialog" aria-modal="true" aria-label="Change name">
        <JoinPick {store} />
        {#if store.phase === 'name_entry'}
          <JoinName {store} onclose={() => (store.phase = 'pick_name')} />
        {/if}
      </div>
    {/if}
  {:else if store.phase === 'claimed_elsewhere'}
    <div class="page">
      <div class="scroll">
        <div class="hdr" style="padding-bottom:10px">
          <div class="h2">You're already in this group on Evenly</div>
          <div class="sub">This browser's name was linked to an Evenly account, so the group lives in the app now.</div>
        </div>
        <a class="btn" href={`splitevenly://j/${token}`}>Open Evenly</a>
        <div class="spacer"></div>
        <button type="button" class="btn btn--ghost btn--sm" onclick={() => store.forget()}>
          That wasn't me. Join with my own name
        </button>
      </div>
    </div>
  {:else if store.phase === 'failed'}
    <div class="page">
      <div class="scroll">
        <div class="hdr" style="padding-bottom:10px">
          <div class="h2">Couldn't open the invite</div>
          <div class="sub">Check your connection and try again.</div>
        </div>
        <button type="button" class="btn" onclick={() => store.load()}>Try again</button>
      </div>
    </div>
  {:else}
    <div class="page">
      <div class="scroll">
        <div class="hdr" style="padding-bottom:10px">
          <div class="h2">This invite link doesn't work anymore</div>
          <div class="sub">
            The group may have been deleted, or the link was changed. Ask whoever invited you to send it again.
          </div>
        </div>
      </div>
    </div>
  {/if}
</div>

<style>
  .group-underlay { display: flex; flex-direction: column; flex: 1; min-height: 0; }
  .identity-picker { position: fixed; inset: 0; z-index: 25; max-width: 480px; margin: auto; display: flex; flex-direction: column; background: var(--page); }
</style>
