<script lang="ts">
  /**
   * The web group page (docs/features/web-group-page.md): the whole group for someone without the app,
   * built as the app's group screen (web/AGENTS.md, "The web is the app in a browser").
   *
   * Two tabs on a bottom bar, as the app's `GroupHomeScreen` (Overview needs an account, so it is left
   * out): **Expenses** is `GroupExpensesTab` (Active / All / Settled, day bands, expense cards, the
   * "Needs your pick" section, the Add expense button) and **Balances** is `GroupBalancesTab` (You owe /
   * Owes you, one card per person at the difference, opening to the expenses on both sides).
   *
   * The left-edge strip marks every expense the guest is part of, and nothing on the page explains it:
   * repetition teaches it, the same rule as the app's expense rows.
   */
  import { onMount, tick } from 'svelte';
  import ErrorBanner from '../../components/ErrorBanner.svelte';
  import Avatar from '../../components/Avatar.svelte';
  import IdentityBar from '../../components/IdentityBar.svelte';
  import Icon from '../../components/Icon.svelte';
  import { money, shortDate } from '../../lib/format.ts';
  import { category, dayLabel, tint } from '../../lib/category.ts';
  import { GroupStore } from '../../lib/group.svelte.ts';
  import type { GroupExpense } from '../../lib/api.ts';
  import type { NetDebt } from '../../lib/money/balances.ts';
  import SettleSheet from './SettleSheet.svelte';
  import ExpenseSheet from './ExpenseSheet.svelte';
  import ExpenseForm from './ExpenseForm.svelte';
  import MembersSheet from './MembersSheet.svelte';
  import FinishSplitting from './FinishSplitting.svelte';
  import { openBackLayer } from '../../lib/back.ts';
  import { takeFinishedPicks, type FinishedPicks } from '../../lib/navigate.ts';
  import { watchChanges } from '../../lib/changePoll.ts';
  import ClaimLayer from '../ClaimLayer.svelte';
  import { ClaimStore } from '../../lib/store.svelte.ts';
  import { prefetchBill } from '../../lib/prefetch.ts';

  interface Props {
    store: GroupStore;
    onhome: () => void;
    onNotMe: () => void;
    onIdentityChanged: () => void;
  }

  const { store, onhome, onNotMe, onIdentityChanged }: Props = $props();

  let tab = $state<'expenses' | 'balances'>('expenses');
  let sub = $state<'Active' | 'All' | 'Settled'>('Active');
  let settledOpen = $state<Record<string, boolean>>({});
  let picksOpen = $state(true);
  let expanded = $state<Record<string, boolean>>({});
  let settling = $state<NetDebt | null | 'pick'>(null);
  let adding = $state(false);
  let addingMember = $state(false);
  /** A By-items bill just saved: the app's Finish splitting chooser comes next. */
  let finishing = $state<{ title: string; billToken: string } | null>(null);
  let openId = $state<string | null>(null);
  let toast = $state<string | null>(null);
  /** The bill whose items are being picked, over this page. */
  let picking = $state.raw<ClaimStore | null>(null);

  // Switching tabs is not a Back step, but Back from Balances lands on Expenses before leaving the site,
  // as Android's back does on the app's bottom bar.
  $effect(() => (tab === 'balances' ? openBackLayer(() => (tab = 'expenses')) : undefined));

  onMount(() => {
    // A store handed a view it already read starts drawn; the change check below keeps it fresh.
    if (!store.view) void store.load();
    const picks = takeFinishedPicks();
    if (picks) showBalanceAfter(picks, true);
    // Another person's change shows in about 3s: a tiny "anything new?" check, then a full read only
    // when the group's doorbell moved (lib/changePoll.ts).
    return watchChanges({
      token: () => store.token,
      known: () => store.view?.version,
      reload: () => store.load(),
      // A bill open over the page runs its own check; closing it re-reads the group.
      paused: () => store.busy || store.phase === 'gone' || picking !== null,
    });
  });

  const view = $derived(store.view);
  const today = new Date().toISOString().slice(0, 10);

  /** Day sections narrowed to the sub-tab, the app's `VisibleDay`. */
  const days = $derived.by(() => {
    const out: Array<{ date: string; active: GroupExpense[]; settled: GroupExpense[] }> = [];
    for (const e of view?.expenses ?? []) {
      const done = store.settled(e);
      if (sub === 'Active' && done) continue;
      if (sub === 'Settled' && !done) continue;
      let day = out[out.length - 1];
      if (!day || day.date !== e.date) {
        day = { date: e.date, active: [], settled: [] };
        out.push(day);
      }
      (done ? day.settled : day.active).push(e);
    }
    return out;
  });
  const opened = $derived(view?.expenses.find((e) => e.id === openId) ?? null);

  // The bills most likely to be tapped next are read ahead, and again whenever the group changes, so "Pick items"
  // opens with its items on screen. Capped: a long "Needs your pick" list is not worth a call per row.
  $effect(() => {
    if (!view || view.readOnly || picking) return;
    const next = [opened, ...store.waiting.slice(0, 3)].map((e) => (e ? store.billToken(e) : null));
    for (const token of new Set([finishing?.billToken ?? null, ...next])) {
      if (token) prefetchBill(token, view.version ?? 0);
    }
  });

  function pick(event: MouseEvent, billToken: string) {
    if (!view || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    const expense = view.expenses.find((e) => store.billToken(e) === billToken) ?? null;
    const claim = new ClaimStore();
    claim.openFromGroup({
      onhome: closePick,
      ondone: async (picks) => {
        // Read first, under the button's spinner: the balance must never show without the picks just made.
        const fresh = await store.load();
        if (picking !== claim) return;
        picking = null;
        showBalanceAfter(picks, fresh);
      },
      billToken,
      sessionToken: store.sessionToken,
      identity: { ...view.me },
      header: {
        kind: 'group',
        groupName: view.header.groupName,
        title: expense?.title ?? finishing?.title ?? 'Bill',
        currency: expense?.currency ?? view.header.baseCurrency,
        totalSubunits: expense?.amountSubunits ?? 0,
        itemCount: expense?.lineCount ?? 0,
        claimedCount: 0,
        participantCount: expense?.participantIds.length ?? 0,
      },
      version: view.version ?? 0,
      details: expense ? { ...view, expenses: [expense], extras: [] } : null,
      onrelease: () => {
        picking = null;
        onIdentityChanged();
      },
    });
    openId = null;
    picking = claim;
    // Its question is answered; Back from the items goes to the group, not to asking it again.
    finishing = null;
  }

  /** "I'm done" on a bill ends here: Balances, with the payer's card open so this bill and Settle up are in view. */
  function showBalanceAfter(picks: FinishedPicks, fresh: boolean) {
    tab = 'balances';
    if (picks.payerUserId && picks.payerUserId !== store.me) {
      const key = picks.payerUserId + picks.currency;
      expanded = { ...expanded, [key]: true };
      void tick().then(() => document.getElementById(`bal-${key}`)?.scrollIntoView({ block: 'nearest' }));
    }
    flash(
      fresh
        ? `Saved. Your share of ${picks.title} is ${money(picks.shareSubunits, picks.currency)}`
        : "Saved, but these balances may be out of date. They'll refresh on their own.",
    );
  }

  function closePick() {
    picking = null;
    void store.load();
  }

  /** What is open between the guest and [peer], both directions, for the card's breakdown. Extra money has no date. */
  function linesFor(peer: string, currency: string) {
    const out: Array<{ id: string; title: string; date: string | null; subunits: number; mine: boolean }> = [];
    for (const e of view?.expenses ?? []) {
      const mine = e.payerUserId === store.me;
      if ((!mine && e.payerUserId !== peer) || e.currency !== currency) continue;
      const debtor = mine ? peer : store.me;
      const left = e.shares.filter((s) => s.userId === debtor).reduce((t, s) => t + Math.max(s.remainingSubunits, 0), 0);
      if (left > 0) out.push({ id: e.id, title: e.title, date: e.date, subunits: left, mine });
    }
    for (const x of view?.extras ?? []) {
      const mine = x.fromUserId === store.me && x.toUserId === peer;
      if ((!mine && !(x.fromUserId === peer && x.toUserId === store.me)) || x.currency !== currency) continue;
      const title = mine ? 'You paid extra' : `${store.name(peer)} paid extra`;
      out.push({ id: 'extra', title, date: null, subunits: x.leftSubunits, mine });
    }
    return out;
  }

  const sections = $derived([
    { kind: 'out', label: 'You owe', rows: store.debts.iOwe },
    { kind: 'in', label: 'Owes you', rows: store.debts.owedToMe },
    { kind: 'even', label: 'Even', rows: store.debts.even },
  ] as const);

  function flash(message: string) {
    if (!message) return;
    toast = message;
    setTimeout(() => (toast = null), 3500);
  }
</script>

{#snippet expenseRow(e: GroupExpense)}
  {@const stake = store.stake(e)}
  {@const done = store.settled(e)}
  {@const cat = category(e.categoryId)}
  {@const payer = store.name(e.payerUserId)}
  <button type="button" class="xrow" class:in={store.involved(e)} onclick={() => (openId = e.id)}>
    <span class="xtile" style="background:{done ? 'var(--green-tint)' : tint(cat.color)};color:{done ? 'var(--green)' : cat.color}">
      <Icon name={done ? 'check' : cat.icon} size={20} />
    </span>
    <span class="xmid">
      <span class="xt">{e.title}</span>
      <!-- As in the app: the total lives here, in grey, so the right side is only ever what it means for you. -->
      <span class="xs">
        <Avatar name={payer} me={e.payerUserId === store.me} />
        <span class="xs-t">{payer} paid · {money(e.amountSubunits, e.currency)}</span>
      </span>
    </span>
    <span class="xend">
      {#if done}
        <span class="tag tag--green"><Icon name="check" size={14} />Settled</span>
      {:else if stake}
        <span class="stake" class:owed={stake.owedToMe}>
          <span class="stake-l">{stake.owedToMe ? "you're owed" : 'you owe'}</span>
          <span class="mono stake-v">{money(stake.subunits, e.currency)}</span>
        </span>
      {:else}
        <span class="mono xamt">{money(e.amountSubunits, e.currency)}</span>
      {/if}
      <span class="xchev"><Icon name="chevR" size={16} /></span>
    </span>
  </button>
{/snippet}

{#snippet uncounted()}
  {@const n = store.uncounted.length}
  <div class="unc">
    <div class="unc-h"><b>{n === 1 ? "1 bill isn't" : `${n} bills aren't`} in your balance yet.</b> Open {n === 1 ? 'it' : 'one'} to check who had what.</div>
    {#each store.uncounted as e (e.id)}
      <button type="button" class="unc-r" onclick={() => (openId = e.id)}>
        <span class="grow">
          <span class="baln">{e.title}</span>
          <span class="bals">{store.name(e.payerUserId)} paid</span>
        </span>
        <span class="mono xamt">{money(e.amountSubunits, e.currency)}</span>
        <span class="xchev"><Icon name="chevR" size={18} /></span>
      </button>
    {/each}
  </div>
{/snippet}

{#if store.phase === 'gone'}
  <div class="page">
    <div class="scroll center" style="padding-top:80px">
      <div class="h2">This group session has ended</div>
      <div class="sub">If the invite is still active, you can rejoin.</div>
      <div class="spacer"></div>
      <button type="button" class="btn" onclick={onNotMe}>Open invite again</button>
    </div>
  </div>
{:else if store.phase === 'loading' || !view}
  <div class="page">
    <div class="scroll center" style="padding-top:80px">
      {#if store.phase === 'failed'}
        <div class="h2">Couldn't load the group</div>
        <div class="sub">Check your connection and try again.</div>
        <div class="spacer"></div>
        <button type="button" class="btn" onclick={() => store.load()}>Try again</button>
      {:else}
        <div class="spin" style="margin:0 auto 14px"></div>
        <p class="sub">Loading the group…</p>
      {/if}
    </div>
  </div>
{:else}
  <div class="page">
    <IdentityBar name={view.me.name} {onhome} onchange={onNotMe} />
    <header class="topbar gtop">
      <span class="gemoji" aria-hidden="true">{view.header.emoji}</span>
      <div class="tb-titles">
        <div class="tb-title">{tab === 'expenses' ? view.header.groupName : 'Balances'}</div>
      </div>
    </header>

    {#if tab === 'expenses'}
      <!-- MembersStrip (GroupMembers.kt): who is here, and a one-tap way to add more. -->
      {@const solo = view.members.length <= 1}
      <button
        type="button"
        class="mstrip"
        class:mstrip--solo={solo}
        disabled={view.readOnly}
        aria-label={view.readOnly ? undefined : `${view.members.length} members. Add someone`}
        onclick={() => (addingMember = true)}
      >
        <span class="mstack">
          {#each view.members.slice(0, 4) as m (m.userId)}
            <Avatar name={m.name} me={m.userId === store.me} size="sm" />
          {/each}
          {#if view.members.length > 4}<span class="mmore">+{view.members.length - 4}</span>{/if}
        </span>
        <span class="grow mlabel">
          <span class="mcount">{solo ? 'Just you' : `${view.members.length} members`}</span>
          {#if solo && !view.readOnly}<span class="msub">Add the people you split with</span>{/if}
        </span>
        {#if !view.readOnly}
          <span class="mpill"><Icon name="plus" size={14} />{solo ? 'Add people' : 'Add'}</span>
        {/if}
      </button>
      <div class="segwrap">
        <div class="seg" role="tablist" aria-label="Which expenses">
          {#each ['Active', 'All', 'Settled'] as const as opt (opt)}
            <button type="button" role="tab" aria-selected={sub === opt} onclick={() => (sub = opt)}>{opt}</button>
          {/each}
        </div>
      </div>
    {/if}

    <div class="gscroll">
      {#if view.readOnly}
        <div class="note note--blue gnote">
          {view.me.name} is linked to an Evenly account now, so changes happen in the app. This page still shows the group.
        </div>
      {/if}

      {#if tab === 'expenses'}
        {#if store.waiting.length > 0 && !view.readOnly}
          <!-- UnresolvedBillsSection: a tinted, collapsible to-do above the feed. -->
          <div class="picks">
            <button type="button" class="picks-h" aria-expanded={picksOpen} onclick={() => (picksOpen = !picksOpen)}>
              <Icon name="checkCircle" size={18} />
              <span class="grow">Needs your pick</span>
              <span class="picks-n">{store.waiting.length}</span>
              <Icon name={picksOpen ? 'chevU' : 'chevD'} size={18} />
            </button>
            {#if picksOpen}
              {#each store.waiting as e (e.id)}
                <a class="picks-r" href={`/b/${store.billToken(e)}?from=group`} onclick={(ev) => pick(ev, store.billToken(e)!)}>
                  <span class="grow">
                    <span class="picks-t">{e.title}</span>
                    <span class="picks-s">{store.name(e.payerUserId)} paid · {money(e.amountSubunits, e.currency)}</span>
                  </span>
                  <span class="btn btn--sm btn--tonal" style="width:auto">Pick items</span>
                </a>
              {/each}
            {/if}
          </div>
        {/if}

        {#if days.length === 0}
          <div class="empty">
            <span class="empty-ic"><Icon name="receipt" size={28} /></span>
            <div class="h2">{(view.expenses ?? []).length === 0 ? 'No expenses yet' : 'Nothing here'}</div>
            <p class="sub">
              {(view.expenses ?? []).length === 0
                ? 'Add the first expense and Evenly tracks who owes whom.'
                : `No ${sub.toLowerCase()} expenses in this group yet.`}
            </p>
            {#if !view.readOnly}
              <button type="button" class="btn" style="margin-top:16px" onclick={() => (adding = true)}>Add expense</button>
            {/if}
          </div>
        {/if}

        {#each days as day (day.date)}
          <div class="dayband">{dayLabel(day.date, today)}</div>
          {#each day.active as e (e.id)}
            {@render expenseRow(e)}
          {/each}
          {#if day.settled.length > 0}
            {#if sub === 'Settled'}
              {#each day.settled as e (e.id)}
                {@render expenseRow(e)}
              {/each}
            {:else}
              <button
                type="button"
                class="xrow xrow--tray"
                aria-expanded={!!settledOpen[day.date]}
                onclick={() => (settledOpen = { ...settledOpen, [day.date]: !settledOpen[day.date] })}
              >
                <span class="xtile" style="background:var(--blue-tint);color:var(--blue)"><Icon name="check" size={20} /></span>
                <span class="xmid"><span class="xt" style="color:var(--ink-2)">Settled ({day.settled.length})</span></span>
                <span class="xchev"><Icon name={settledOpen[day.date] ? 'chevU' : 'chevD'} size={16} /></span>
              </button>
              {#if settledOpen[day.date]}
                {#each day.settled as e (e.id)}
                  {@render expenseRow(e)}
                {/each}
              {/if}
            {/if}
          {/if}
        {/each}
        <div style="height:88px"></div>
      {:else}
        <!-- GroupBalancesTab -->
        {#if store.uncounted.length > 0}
          <div style="padding:16px 16px 0">{@render uncounted()}</div>
        {/if}
        {#if sections.every((x) => x.rows.length === 0) && store.uncounted.length > 0}
          <div class="empty"><p class="sub">Nothing else to settle right now.</p></div>
        {:else if sections.every((x) => x.rows.length === 0)}
          <div class="empty">
            <span class="empty-ic" style="color:var(--green)"><Icon name="checkCircle" size={28} /></span>
            <div class="h2">All settled here 🎉</div>
            <p class="sub">No one owes anyone right now.</p>
          </div>
        {:else}
          <div class="bal">
            {#each sections as section (section.kind)}
              {#if section.rows.length > 0}
                <section>
                  <div class="sec">{section.label}</div>
                  <div class="balcards">
                    {#each section.rows as d (d.creditorUserId + d.debtorUserId + d.currency)}
                      {@const peer = d.debtorUserId === store.me ? d.creditorUserId : d.debtorUserId}
                      {@const key = peer + d.currency}
                      {@const lines = linesFor(peer, d.currency)}
                      {@const bills = lines.filter((l) => l.date !== null).length}
                      <div class="evcard" id={`bal-${key}`}>
                        <button
                          type="button"
                          class="balrow"
                          aria-expanded={!!expanded[key]}
                          onclick={() => (expanded = { ...expanded, [key]: !expanded[key] })}
                        >
                          <Avatar name={store.name(peer)} size="sm" />
                          <span class="grow">
                            <span class="baln">{store.name(peer)}</span>
                            <span class="bals">
                              {bills === 0
                                ? (lines[0]?.title ?? 'Tap to see details')
                                : `${bills} ${bills === 1 ? 'expense' : 'expenses'}`}
                            </span>
                          </span>
                          {#if section.kind === 'even'}
                            <span class="bals">You're even</span>
                          {:else}
                            <span class="tag mono" class:tag--owed={section.kind === 'in'} class:tag--owe={section.kind === 'out'}
                              >{money(d.amountSubunits, d.currency)}</span
                            >
                          {/if}
                          <span style="color:var(--ink-3)"><Icon name={expanded[key] ? 'chevU' : 'chevD'} size={18} /></span>
                        </button>
                        {#if expanded[key]}
                          <div class="balbd">
                            {#each [section.kind === 'in', section.kind !== 'in'] as mine (mine)}
                              {@const side = lines.filter((l) => l.mine === mine)}
                              {#if side.length > 0}
                                {#if d.cancelledSubunits > 0}
                                  <div class="balside">
                                    <span>{mine ? `${store.name(peer)} owes you` : `You owe ${store.name(peer)}`}</span>
                                    <span class="mono">{money(side.reduce((t, l) => t + l.subunits, 0), d.currency)}</span>
                                  </div>
                                {/if}
                                {#each side as l (l.id)}
                                  {#if l.date === null}
                                    <div class="balline">
                                      <span class="grow"><span class="balline-t">{l.title}</span></span>
                                      <span class="mono balline-a">{money(l.subunits, d.currency)}</span>
                                    </div>
                                  {:else}
                                  <button type="button" class="balline" onclick={() => (openId = l.id)}>
                                    <span class="grow">
                                      <span class="balline-t">{l.title}</span>
                                      <span class="balline-d">{shortDate(l.date)}</span>
                                    </span>
                                    <span class="mono balline-a">{money(l.subunits, d.currency)}</span>
                                  </button>
                                  {/if}
                                {/each}
                              {/if}
                            {/each}
                            {#if !view.readOnly && section.kind !== 'even'}
                              <button type="button" class="btn" style="margin:4px 0 8px" onclick={() => (settling = d)}>
                                {section.kind === 'in' ? `${store.name(peer)} paid me` : `Settle up with ${store.name(peer)}`}
                              </button>
                            {/if}
                          </div>
                        {/if}
                      </div>
                    {/each}
                  </div>
                </section>
              {/if}
            {/each}
          </div>
        {/if}
        <div style="height:24px"></div>
      {/if}
    </div>

    {#if tab === 'expenses' && !view.readOnly && days.length > 0}
      <!-- EvFab: 48px, 16px corners, plus + "Add expense". -->
      <button type="button" class="fab" onclick={() => (adding = true)}><Icon name="plus" size={20} />Add expense</button>
    {/if}

    <!-- EvBottomNav, iOS island: Expenses · Balances. -->
    <nav class="bnav" aria-label="Group sections">
      <button type="button" class:on={tab === 'expenses'} aria-current={tab === 'expenses' ? 'page' : undefined} onclick={() => (tab = 'expenses')}>
        <Icon name="receipt" size={22} /><span>Expenses</span>
      </button>
      <button type="button" class:on={tab === 'balances'} aria-current={tab === 'balances' ? 'page' : undefined} onclick={() => (tab = 'balances')}>
        <Icon name="swap" size={22} /><span>Balances</span>
        {#if store.debts.iOwe.length > 0}<i class="bdot" aria-label="You owe someone"></i>{/if}
      </button>
    </nav>

    {#if toast}<div class="gp-toast" role="status">{toast}</div>{/if}
  </div>
  {#if settling}
    <SettleSheet
      {store}
      forDebt={settling === 'pick' ? undefined : settling}
      onclose={() => (settling = null)}
      ondone={(m) => {
        settling = null;
        flash(m);
      }}
    />
  {/if}
  {#if opened}
    <ExpenseSheet {store} expense={opened} onclose={() => (openId = null)} onsaved={flash} onpick={pick} onchange={onNotMe} />
  {/if}
  {#if addingMember}
    <MembersSheet {store} onclose={() => (addingMember = false)} />
  {/if}
  {#if adding}
    <ExpenseForm
      {store}
      onclose={() => (adding = false)}
      onsaved={(m, billToken, title) => {
        adding = false;
        flash(m);
        if (billToken) finishing = { title, billToken };
      }}
    />
  {/if}
  {#if finishing}
    <FinishSplitting title={finishing.title} billToken={finishing.billToken} onclose={() => (finishing = null)} onpick={pick} />
  {/if}
  {#if picking}
    <ClaimLayer store={picking} onclose={closePick} onproblem={flash} />
  {/if}
{/if}
{#if store.phase === 'ready' && !view}
  <ErrorBanner message="Couldn't load the group." />
{/if}

<style>
  .gtop {
    padding-left: 12px;
    gap: 10px;
    border-bottom: none;
  }
  .gemoji {
    font-size: 22px;
    line-height: 1;
    flex: none;
  }
  .mstrip {
    flex: none;
    display: flex;
    align-items: center;
    gap: 10px;
    width: calc(100% - 32px);
    margin: 4px 16px 0;
    padding: 10px 12px;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: 12px;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .mstrip:disabled {
    cursor: default;
  }
  .mstrip--solo {
    background: var(--blue-tint);
    border-color: var(--blue-tint);
  }
  .mstack {
    display: flex;
  }
  .mstack > :global(*) + :global(*) {
    margin-left: -8px;
  }
  .mstack :global(.av) {
    box-shadow: 0 0 0 2px var(--surface);
  }
  .mmore {
    width: 32px;
    height: 32px;
    border-radius: 50%;
    background: var(--border);
    color: var(--ink-2);
    display: grid;
    place-items: center;
    font-size: 13px;
    font-weight: 600;
  }
  .mlabel {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .mcount {
    font-size: 17px;
    font-weight: 600;
  }
  .msub {
    font-size: 15px;
    color: var(--ink-2);
  }
  .mpill {
    flex: none;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 6px 12px;
    border-radius: 99px;
    background: var(--blue-tint);
    color: var(--blue);
    font-size: 15px;
    font-weight: 600;
  }
  .mstrip--solo .mpill {
    background: var(--blue);
    color: #fff;
  }
  .segwrap {
    flex: none;
    padding: 8px 16px;
  }
  .gscroll {
    flex: 1;
    overflow-y: auto;
    padding-bottom: calc(96px + env(safe-area-inset-bottom));
  }
  .gnote {
    margin: 8px 16px;
  }

  /* UnresolvedBillsSection */
  .picks {
    margin: 10px 16px 4px;
    border: 1px solid var(--blue-tint-2);
    border-radius: 14px;
    overflow: hidden;
  }
  .picks-h {
    display: flex;
    align-items: center;
    gap: 9px;
    width: 100%;
    padding: 11px 13px;
    background: var(--blue-tint);
    border: none;
    color: var(--blue);
    font: 600 16px var(--font);
    text-align: left;
    cursor: pointer;
  }
  .picks-n {
    background: var(--border-strong);
    color: var(--ink);
    border-radius: 6px;
    padding: 2px 7px;
    font-size: 15px;
  }
  .picks-r {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 12px 13px;
    border-top: 1px solid var(--border);
    text-decoration: none;
    color: inherit;
  }
  .picks-t {
    display: block;
    font-size: 17px;
    font-weight: 600;
    color: var(--ink);
  }
  .picks-s {
    display: block;
    font-size: 15px;
    color: var(--ink-2);
    margin-top: 2px;
  }

  /* EvDayHeader: a full-width surface band. */
  .dayband {
    background: var(--surface);
    padding: 14px 16px 6px;
    font-size: 16px;
    font-weight: 600;
    letter-spacing: 0.015em;
    color: var(--ink-2);
    margin-bottom: 4px;
  }

  /* ExpenseRowCard */
  .xrow {
    position: relative;
    display: flex;
    align-items: center;
    gap: 12px;
    width: calc(100% - 32px);
    margin: 4px 16px;
    padding: 12px 14px;
    background: var(--page);
    border: 1px solid var(--border);
    border-radius: 14px;
    overflow: hidden;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .xrow:active {
    background: var(--surface);
  }
  .xrow.in::before {
    content: '';
    position: absolute;
    left: 0;
    top: 0;
    bottom: 0;
    width: 3px;
    background: var(--blue);
  }
  .xrow--tray {
    background: var(--surface);
  }
  .xtile {
    flex: none;
    width: 40px;
    height: 40px;
    border-radius: 11px;
    display: grid;
    place-items: center;
  }
  .xmid {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .xt {
    font-size: 16px;
    font-weight: 600;
    color: var(--ink);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  /* ExpenseRowCard's sub line: payer badge, then "X paid · total" in grey. */
  .xs {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
    font-size: 14px;
    color: var(--ink-2);
  }
  .xs-t {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .xend {
    flex: none;
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .xchev {
    color: var(--ink-3);
    display: flex;
  }
  /* Owed to you is green; you owe is plain ink. Label small, amount large, as in the app. */
  .stake {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    color: var(--ink);
  }
  .stake.owed {
    color: var(--green);
  }
  .stake-l {
    font-size: 12px;
    font-weight: 600;
  }
  .stake-v {
    font-size: 17px;
    font-weight: 600;
  }
  .xamt {
    font-size: 15px;
    color: var(--ink-2);
  }

  /* Bills with no split to add up yet, so no balance here can include them. */
  .unc {
    border: 1px solid var(--border);
    border-radius: var(--r-card);
    overflow: hidden;
    text-align: left;
  }
  .unc-h {
    padding: 14px 16px;
    background: var(--surface);
    font-size: 17px;
    line-height: 1.4;
  }
  .unc-r {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 56px;
    padding: 12px 16px;
    border: none;
    border-top: 1px solid var(--border);
    background: none;
    color: var(--ink);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }

  /* EvEmptyState */
  .empty {
    text-align: center;
    padding: 48px 24px;
  }
  .empty-ic {
    display: inline-grid;
    place-items: center;
    width: 56px;
    height: 56px;
    border-radius: 16px;
    background: var(--surface);
    color: var(--ink-2);
    margin-bottom: 14px;
  }

  /* GroupBalancesTab */
  .bal {
    padding: 16px;
    display: flex;
    flex-direction: column;
    gap: 20px;
  }
  .balcards {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .balrow {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    padding: 12px 16px;
    background: none;
    border: none;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .baln {
    display: block;
    font-size: 18px;
    font-weight: 600;
  }
  .bals {
    display: block;
    font-size: 16px;
    color: var(--ink-2);
  }
  .balbd {
    background: var(--surface);
    padding: 8px 16px;
  }
  .balside {
    display: flex;
    justify-content: space-between;
    padding: 8px 0 4px;
    font-size: 15px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .balline {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    padding: 8px 0;
    background: none;
    border: none;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .balline-t {
    display: block;
    font-size: 17px;
  }
  .balline-d {
    display: block;
    font-size: 15px;
    color: var(--ink-2);
  }
  .balline-a {
    font-size: 18px;
    font-weight: 600;
    color: var(--ink);
  }

  /* EvFab */
  .fab {
    position: fixed;
    right: max(16px, calc(50vw - 240px + 16px));
    bottom: calc(92px + env(safe-area-inset-bottom));
    height: 48px;
    padding: 0 16px;
    border-radius: 16px;
    border: none;
    background: var(--blue);
    color: #fff;
    display: flex;
    align-items: center;
    gap: 7px;
    font: 600 17px var(--font);
    cursor: pointer;
    z-index: 5;
  }
  .fab:active {
    background: var(--blue-press);
  }

  /* EvBottomNav, iOS: a floating island with two items. */
  .bnav {
    position: fixed;
    left: 50%;
    transform: translateX(-50%);
    bottom: calc(8px + env(safe-area-inset-bottom));
    width: min(calc(100% - 24px), 456px);
    display: flex;
    gap: 6px;
    padding: 6px;
    background: var(--page);
    border: 1px solid var(--border);
    border-radius: 28px;
    box-shadow: 0 8px 24px rgba(11, 18, 32, 0.1);
    z-index: 6;
  }
  .bnav button {
    position: relative;
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 2px;
    padding: 8px 0;
    border: none;
    border-radius: 22px;
    background: none;
    /* Ink, not grey: unselected tabs were too faint to read (owner, 2026-12-18). Blue when on, ink when off. */
    color: var(--ink);
    font: 600 15px var(--font);
    cursor: pointer;
  }
  .bnav button.on {
    background: var(--blue-tint);
    color: var(--blue);
  }
  .bdot {
    position: absolute;
    top: 8px;
    left: calc(50% + 10px);
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--blue);
  }

  .gp-toast {
    position: fixed;
    left: 50%;
    transform: translateX(-50%);
    bottom: calc(160px + env(safe-area-inset-bottom));
    background: var(--ink);
    color: #fff;
    padding: 11px 16px;
    border-radius: 12px;
    font-size: 16px;
    width: max-content;
    max-width: calc(100% - 32px);
    z-index: 30;
  }
</style>
