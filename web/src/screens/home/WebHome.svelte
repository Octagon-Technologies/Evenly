<script lang="ts">
  /**
   * "Your groups": the web home page, under a returning guest's group page on `/j/` (mockup
   * `design/web-home-mockup.html`, owner 2026-12-13). Back from the group lands here instead of leaving the
   * site; Back from here leaves.
   *
   * It is the app's Home (`ui/screen/home/HomeScreen.kt`: title row, All / Groups / One-time, `GroupRow`) with
   * only what a browser knows: the links this phone holds a session on (`session.ts` `joinedLinks`), read live
   * in one `web-claim` `home` call. No create or join button: the web cannot make groups.
   */
  import { onMount } from 'svelte';
  import Feather from '../../components/Feather.svelte';
  import FeatherLoader from '../../components/FeatherLoader.svelte';
  import AppBlock from '../../components/AppBlock.svelte';
  import { api, homeApi, type HomeAmount, type HomeEntry } from '../../lib/api.ts';
  import { forgetLink, joinedLinks, rememberLink, saveInviteSession, seenLink, type JoinedLink } from '../../lib/session.ts';
  import { money } from '../../lib/format.ts';
  import { openInPlace } from '../../lib/navigate.ts';
  import { prefetchView } from '../../lib/prefetch.ts';
  import { ClaimStore } from '../../lib/store.svelte.ts';
  import ClaimLayer from '../ClaimLayer.svelte';

  interface Props {
    /** The invite token of the group this page sits under: its row reopens it without a reload. */
    currentToken: string;
    onopencurrent: () => void;
  }

  const { currentToken, onopencurrent }: Props = $props();

  type Live = Extract<HomeEntry, { ok: true }> & { link: JoinedLink; unread: boolean };
  type Dead = { link: JoinedLink; name: string; emoji: string; quick: boolean };

  let phase = $state<'loading' | 'ready' | 'failed'>('loading');
  let live = $state<Live[]>([]);
  let dead = $state<Dead[]>([]);
  let tab = $state<'All' | 'Groups' | 'One-time'>('All');

  async function load() {
    // Rows already on screen stay there while they are read again.
    if (phase !== 'ready') phase = 'loading';
    const links = joinedLinks();
    try {
      const { entries } = await homeApi.read(links.map((l) => ({ token: l.token, sessionToken: l.sessionToken })));
      const rows: Live[] = [];
      const gone: Dead[] = [];
      for (const entry of entries) {
        const link = links.find((l) => l.token === entry.token);
        if (!link) continue;
        const seen = seenLink(link.token);
        if (!entry.ok) {
          // A released or removed session is simply not this browser's any more; a deleted group or revoked
          // link stays, named, with a way to clear it (the app's rule for a group that vanishes).
          if (entry.reason === 'gone') {
            gone.push({ link, name: seen?.name || 'A group', emoji: seen?.emoji ?? '', quick: false });
          }
          continue;
        }
        const name = entry.kind === 'bill' ? (entry.billTitle ?? entry.groupName) : entry.groupName;
        rows.push({ ...entry, link, unread: seen?.version != null && entry.version > seen.version });
        rememberLink(link.token, { version: seen?.version ?? entry.version, name, emoji: entry.emoji });
      }
      // A bill link in a group this phone also joined is already inside that group's row.
      const groups = new Set(rows.filter((r) => r.kind === 'group').map((r) => r.groupId));
      const seenGroups = new Set<string>();
      live = rows
        .filter((r) => {
          if (r.kind === 'bill') return r.quick || !groups.has(r.groupId);
          if (seenGroups.has(r.groupId)) return false;
          seenGroups.add(r.groupId);
          return true;
        })
        // Newest activity first, as the app's Home.
        .sort((a, b) => b.version - a.version);
      dead = gone;
      phase = 'ready';
      // The groups most likely to be opened next, so opening one is not a wait.
      for (const r of live.filter((l) => l.kind === 'group' && l.link.token !== currentToken).slice(0, 3)) {
        prefetchView(r.link.token, r.link.sessionToken);
      }
    } catch {
      if (phase !== 'ready') phase = 'failed';
    }
  }

  onMount(() => void load());

  const hasBoth = $derived(live.some((r) => r.quick) && live.some((r) => !r.quick));
  const shown = $derived(
    !hasBoth || tab === 'All' ? live : live.filter((r) => (tab === 'One-time' ? r.quick : !r.quick)),
  );

  /** A one-time bill, open over this page. */
  let bill = $state.raw<ClaimStore | null>(null);
  let toast = $state<string | null>(null);

  function flash(message: string) {
    toast = message;
    setTimeout(() => (toast = null), 3500);
  }

  async function open(row: Live) {
    if (row.kind === 'group' && row.link.token === currentToken) {
      onopencurrent();
      return;
    }
    if (row.kind === 'group') {
      openInPlace(`/j/${row.link.token}`);
      return;
    }
    if (row.quick) {
      bill = new ClaimStore();
      void bill.openFromHome(row.link.token);
      return;
    }
    // A bill link in a group this phone has not opened yet: every link into a group lands on the group.
    const { header } = await api.resolve(row.link.token, row.link.sessionToken).catch(() => ({ header: null }));
    if (header?.groupToken) {
      saveInviteSession(header.groupToken, header.groupName, row.link.sessionToken);
      openInPlace(`/j/${header.groupToken}`);
    } else {
      window.location.href = `/b/${row.link.token}`;
    }
  }

  function remove(row: Dead) {
    forgetLink(row.link);
    dead = dead.filter((d) => d !== row);
  }

  /** "$60.00", or "$60.00 + 1 more" when the guest owes in several currencies; each figure stays in its own. */
  function total(amounts: HomeAmount[]): string {
    const [first, ...rest] = amounts;
    return rest.length ? `${money(first.subunits, first.currency)} + ${rest.length} more` : money(first.subunits, first.currency);
  }

  function subtitle(row: Live): string {
    if (row.quick) return `One-time · ${row.payerName ?? 'Someone'} paid`;
    if (row.kind === 'bill') return row.groupName;
    return `${row.memberCount} ${row.memberCount === 1 ? 'person' : 'people'}`;
  }
</script>

<div class="page">
  <div class="scroll">
    <div class="wh-top">
      <span class="wh-logo"><Feather size={21} /></span>
      <h1 class="wh-h">Your groups</h1>
    </div>
    <p class="wh-sub">Everything you've joined on this phone</p>

    {#if phase === 'loading'}
      <FeatherLoader label="Loading your groups…" />
    {:else if phase === 'failed'}
      <p class="wh-sub" style="margin-top:24px">Couldn't load your groups. Check your connection and try again.</p>
      <button type="button" class="btn" style="margin-top:14px" onclick={() => void load()}>Try again</button>
    {:else}
      {#if hasBoth}
        <div class="seg wh-seg" role="tablist" aria-label="Which groups">
          {#each ['All', 'Groups', 'One-time'] as const as opt (opt)}
            <button type="button" role="tab" aria-selected={tab === opt} onclick={() => (tab = opt)}>{opt}</button>
          {/each}
        </div>
      {/if}

      <div class="wh-list">
        {#each shown as row (row.link.token)}
          <button type="button" class="wh-row" onclick={() => open(row)}>
            <span class="wh-tile" class:wh-tile--bill={row.kind === 'bill'}>{row.kind === 'bill' ? '🧾' : row.emoji || '👥'}</span>
            <span class="wh-grow">
              <span class="wh-t">
                {row.kind === 'bill' ? (row.billTitle ?? row.groupName) : row.groupName}
                {#if row.unread}<span class="wh-dot" aria-label="New activity"></span>{/if}
              </span>
              <span class="wh-s">{subtitle(row)}</span>
            </span>
            {#if row.iOwe.length || row.owedToMe.length}
              <span class="wh-bal">
                {#if row.iOwe.length}
                  <span class="wh-l">you owe</span><span class="wh-a mono">{total(row.iOwe)}</span>
                {/if}
                {#if row.owedToMe.length}
                  <span class="wh-l wh-owed">you're owed</span><span class="wh-a mono wh-owed">{total(row.owedToMe)}</span>
                {/if}
              </span>
            {:else if row.expenseCount > 0}
              <span class="wh-settled">Settled</span>
            {/if}
          </button>
        {/each}

        <!-- What a dead link was is unknown, so it is filed under All only. -->
        {#each !hasBoth || tab === 'All' ? dead : [] as row (row.link.token)}
          <div class="wh-row wh-row--dead">
            <span class="wh-tile">{row.emoji || '👥'}</span>
            <span class="wh-grow">
              <span class="wh-t">{row.name}</span>
              <span class="wh-s">Link no longer works</span>
            </span>
            <button type="button" class="btn btn--text btn--sm wh-remove" onclick={() => remove(row)}>Remove</button>
          </div>
        {/each}
      </div>
    {/if}

    <AppBlock benefit="See your groups on any phone, not just this one." />
  </div>
</div>
{#if toast}<div class="wh-toast" role="status">{toast}</div>{/if}
{#if bill}
  <ClaimLayer
    store={bill}
    onclose={() => {
      bill = null;
      void load();
    }}
    onproblem={flash}
  />
{/if}

<style>
  .wh-toast {
    position: fixed;
    left: 50%;
    transform: translateX(-50%);
    bottom: calc(40px + env(safe-area-inset-bottom));
    z-index: 60;
    padding: 11px 16px;
    border-radius: 14px;
    background: var(--ink);
    color: #fff;
    font-size: 15px;
  }
  .wh-top {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .wh-logo {
    flex: none;
    width: 36px;
    height: 36px;
    border-radius: 10px;
    background: #3762e3;
    color: #fff;
    display: grid;
    place-items: center;
  }
  .wh-h {
    font-size: 28px;
    font-weight: 700;
    letter-spacing: -0.02em;
  }
  .wh-sub {
    font-size: 17px;
    color: var(--ink-2);
    margin-top: 4px;
  }
  .wh-seg {
    margin-top: 16px;
  }
  .wh-list {
    margin-top: 8px;
  }
  /* GroupRow: 46px emoji tile, name over count, balance stack on the right. */
  .wh-row {
    width: 100%;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 0;
    min-height: 70px;
    border: none;
    background: none;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .wh-row + .wh-row {
    border-top: 1px solid var(--border);
  }
  .wh-row--dead {
    cursor: default;
  }
  .wh-row--dead .wh-tile,
  .wh-row--dead .wh-grow {
    opacity: 0.6;
  }
  .wh-tile {
    flex: none;
    width: 46px;
    height: 46px;
    border-radius: 13px;
    background: var(--blue-tint);
    display: grid;
    place-items: center;
    font-size: 24px;
  }
  .wh-tile--bill {
    background: var(--surface);
    font-size: 20px;
  }
  .wh-grow {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .wh-t {
    font-size: 18px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .wh-dot {
    display: inline-block;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--blue);
    margin-left: 6px;
    vertical-align: middle;
  }
  .wh-s {
    font-size: 17px;
    color: var(--ink-2);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .wh-bal {
    flex: none;
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    color: var(--ink);
  }
  .wh-l {
    font-size: 15px;
    font-weight: 600;
  }
  .wh-a {
    font-size: 18px;
    font-weight: 600;
  }
  .wh-owed {
    color: var(--green);
  }
  .wh-settled {
    flex: none;
    font-size: 17px;
    font-weight: 600;
    color: var(--green);
  }
  .wh-remove {
    flex: none;
    width: auto;
  }
</style>
