<script lang="ts">
  /**
   * Frame 4 — the main screen.
   *
   * **Every line is always visible, whatever its state** (spec §2.5). A claimed line changes what it
   * *offers* you, never whether it exists. The temptation to show only "what's left" is far stronger
   * here than in the app, because this screen is claim-first — and giving in to it means Jane can
   * never find the chicken Mary already claimed, can never join it, and the split is silently wrong.
   *
   * **The lines are the app's `AccordionCard`** (ui/screen/bill/BillAssignCard.kt, copied 2026-12-10): a
   * numbered mark (a check once the line is fully assigned), the name, who has it, the price, and a
   * chevron. Open, a one-serving line shows "Who shared this?" chips for everyone on the bill; a
   * multi-serving line shows "Assign each serving", which opens the app's servings sheet. A guest may put
   * anyone on any serving, as the app's phone holder can (decided 2026-12-10).
   */
  import BillCard from '../components/BillCard.svelte';
  import ViewAs from '../components/ViewAs.svelte';
  import ErrorBanner from '../components/ErrorBanner.svelte';
  import SaveStatus from '../components/SaveStatus.svelte';
  import Avatar from '../components/Avatar.svelte';
  import PeopleLine from '../components/PeopleLine.svelte';
  import Icon from '../components/Icon.svelte';
  import AddItemSheet from './AddItemSheet.svelte';
  import ServingsSheet from './ServingsSheet.svelte';
  import BillDetails from './BillDetails.svelte';
  import { amount, money } from '../lib/format.ts';
  import { overMessage, servingSnapshot, type LineView } from '../lib/lines.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store }: { store: ClaimStore } = $props();

  let servingsId = $state<string | null>(null);
  let adding = $state(false);
  /** The bill's Edit expense screen, over the claim list. */
  let editingBill = $state(false);
  let hint = $state<string | null>(null);
  // "Add person" on an open card: the name being typed, and a hint for a taken name.
  let typingFor = $state<string | null>(null);
  let draftName = $state('');
  let nameHint = $state<string | null>(null);
  // One card open at a time, like the app. Opens on the first line nobody holds yet.
  let openId = $state<string | null>(null);
  let opened = false;
  $effect(() => {
    if (opened || store.lines.length === 0) return;
    opened = true;
    openId = (store.lines.find((l) => l.assigned === 0) ?? store.lines[0]).itemId;
  });

  const meId = $derived(store.identity?.userId ?? '');
  const people = $derived(store.peopleOnBill);

  function nameOf(userId: string): string {
    if (userId === meId) return 'You';
    return people.find((p) => p.userId === userId)?.name ?? 'Someone';
  }

  /** Everyone on a one-serving line. */
  function membersOf(line: LineView): string[] {
    return [...new Set(line.slots.flat())];
  }

  /** The card's second line, the app's `assigneeLine`. */
  function assigneeLine(line: LineView): string {
    const names = [...new Set(line.chips.map((c) => (c.isMe ? 'You' : c.name)))];
    if (line.status === 'OVERCLAIMED') return names.join(' + ');
    if (line.quantity > 1 && line.status !== 'RESOLVED') return `${line.assigned} of ${line.quantity} servings`;
    if (names.length === 0) return 'Needs someone';
    if (names.length <= 3) return names.join(' + ');
    return `${names[0]} + ${names.length - 1} others`;
  }

  /** Each person on the line once, even when they hold several servings of it. */
  function holders(line: LineView): LineView['chips'] {
    return line.chips.filter((c, i) => line.chips.findIndex((o) => o.userId === c.userId) === i);
  }

  /** The app's `resultLine` under the chips. */
  function resultLine(line: LineView): string {
    const ids = membersOf(line);
    const total = money(line.lineTotalSubunits, store.currency);
    if (ids.length === 0) return 'No one selected yet';
    if (ids.length === 1) return ids[0] === meId ? `${total} assigned to you` : `${total} assigned to ${nameOf(ids[0])}`;
    return `Split ${ids.length} ways · ${money(Math.round(line.lineTotalSubunits / ids.length), store.currency)} each`;
  }

  function servingsRow(line: LineView): string {
    if (line.left === 0) return `All ${line.quantity} servings assigned`;
    return `${line.assigned} of ${line.quantity} servings assigned`;
  }

  function toggle(line: LineView) {
    if (line.status === "OVERCLAIMED") { servingsId = line.itemId; return; }
    openId = openId === line.itemId ? null : line.itemId;
    typingFor = null;
  }

  function setMembers(line: LineView, ids: string[]) {
    hint = null;
    store.setServings(line.itemId, ids.length > 0 ? [ids] : [], servingSnapshot(line));
  }

  function toggleMember(line: LineView, userId: string) {
    const now = membersOf(line);
    setMembers(line, now.includes(userId) ? now.filter((u) => u !== userId) : [...now, userId]);
  }

  async function addPerson(line: LineView) {
    const name = draftName.trim();
    if (!name) {
      nameHint = 'Type their name first.';
      return;
    }
    const id = await store.addPerson(name);
    if (id === 'blocked') {
      nameHint = 'Someone here already has that name. Add a surname or an initial so plates can be told apart.';
      return;
    }
    if (id === null) return;
    nameHint = null;
    draftName = '';
    typingFor = null;
    if (!membersOf(line).includes(id)) setMembers(line, [...membersOf(line), id]);
  }

  /** A sheet is a real modal: the page behind it must not be tabbable or readable underneath. */
  function fitFix(node: HTMLElement) {
    const update = () => {
      const fix = node.querySelector<HTMLElement>('.fix');
      if (!fix) return;
      fix.hidden = false;
      if (node.scrollHeight > node.clientHeight + 1) fix.hidden = true;
    };
    const observer = new ResizeObserver(update);
    observer.observe(node);
    const mutations = new MutationObserver(update);
    mutations.observe(node, { childList: true, characterData: true, subtree: true });
    update();
    return { destroy() { observer.disconnect(); mutations.disconnect(); } };
  }

  const sheetOpen = $derived(servingsId !== null || adding || editingBill);

  /**
   * People who have actually put themselves on something — not people who tapped "I'm done". The
   * question this answers is "is everyone still working?", and someone who claimed three plates and
   * wandered off has claimed.
   */
  const peopleClaimed = $derived(
    new Set([
      ...(store.bill?.claims ?? []).map((c) => c.user_id),
      ...(store.bill?.shares ?? []).map((s) => s.user_id),
    ]).size,
  );

  /** "Purity added Mango sticky rice". Past tense, because it already happened. */
  function verb(kind: string): string {
    if (kind === 'ADD') return 'added';
    if (kind === 'REMOVE') return 'removed';
    if (kind === 'RELABEL') return 'renamed';
    return 'changed';
  }

  function finish() {
    if (store.myTotalSubunits === 0) {
      // Never a silent dead end (root AGENTS.md §7): the button stays live and says what's missing.
      hint = "You're not on anything yet. Open an item you had and tap You.";
      return;
    }
    void store.setDone(true);
  }
</script>

<div class="page" inert={sheetOpen}>
  <div class="scroll">
    {#if store.header}
      <!-- The way out of a wrong name is the group page's "Viewing as" pill, at the top where it is seen. -->
      <div class="ctop">
        <ViewAs name={store.identity?.name ?? 'you'} onclick={() => store.release()} />
      </div>
      <h1 class="ctitle">What did you have, {store.identity?.name ?? 'you'}?</h1>
      <BillCard
        header={store.header}
        onedit={store.identity ? () => (editingBill = true) : undefined}
        progress={!store.bill ? undefined : {
          claimedSubunits: store.progress.claimedSubunits,
          totalSubunits: store.progress.totalSubunits,
          peopleClaimed,
          peopleTotal: store.peopleOnBill.length,
        }}
      />
    {/if}

    {#if store.error && !store.failedSave}
      <ErrorBanner message={store.error} onretry={() => store.refresh()} />
    {/if}

    <div class="k-sec">
      <span>Items</span>
      <span class="mono">{store.bill ? store.lines.length : (store.header?.itemCount || '')}</span>
    </div>
    <div class="cards">
      {#if !store.bill && !store.error}
        <!-- Opened from the group page before its items arrived: hold their place, never a full-page loader. -->
        {#each { length: Math.min(store.header?.itemCount || 3, 8) } as _, i (i)}
          <div class="acard acard--wait" aria-hidden="true"><span></span><span></span></div>
        {/each}
        <p class="sr" role="status">Loading the items</p>
      {/if}
      {#each store.lines as line, i (line.itemId)}
        {@const open = openId === line.itemId}
        {@const complete = line.status === 'RESOLVED'}
        <div class="acard" class:acard--open={open} class:acard--done={complete && !open}>
          <button
            type="button"
            class="ahead"
            aria-expanded={open}
            aria-label="{line.label}, {assigneeLine(line)}"
            onclick={() => toggle(line)}
          >
            <span class="mark" class:mark--on={complete}>
              {#if complete}
                <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true"
                  ><path d="M3.5 8.5l3 3 6-7" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" /></svg
                >
              {:else}
                {i + 1}
              {/if}
            </span>
            <span class="grow">
              <span class="albl">{line.label}</span>
              {#if line.chips.length > 0 && line.status !== 'OVERCLAIMED' && (line.quantity === 1 || line.status === 'RESOLVED')}
                <PeopleLine people={holders(line)} />
              {:else}
                <span class="asub" class:asub--over={line.status === 'OVERCLAIMED'} class:asub--need={line.assigned === 0}
                  >{assigneeLine(line)}</span
                >
              {/if}
            </span>
            <span class="aamt mono">{money(line.lineTotalSubunits, store.currency)}</span>
            <svg class="chev" class:chev--up={open} viewBox="0 0 16 16" width="14" height="14" aria-hidden="true"
              ><path d="M4 6l4 4 4-4" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" /></svg
            >
          </button>

          {#if line.status === 'OVERCLAIMED'}
            <button type="button" class="over-warning" onclick={() => (servingsId = line.itemId)}>
              <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path d="M12 3l9 16H3l9-16zM12 10v4M12 17h.01" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" /></svg>
              <span class="warning-copy" use:fitFix>{overMessage(line)} <span class="fix">Fix</span></span>
            </button>
          {:else if open}
            <div class="abody">
              {#if line.quantity > 1}
                <div class="k">Assign each serving</div>
                <button type="button" class="srow" onclick={() => (servingsId = line.itemId)}>
                  <span class="srow-t" class:srow-t--warn={!complete}>{servingsRow(line)}</span>
                  <svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"
                    ><path d="M6 4l4 4-4 4" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" /></svg
                  >
                </button>
              {:else}
                {@const members = membersOf(line)}
                <div class="k">Who shared this?</div>
                <div class="chips">
                  {#each people as p (p.userId)}
                    {@const on = members.includes(p.userId)}
                    <button
                      type="button"
                      class="chip chip--pick"
                      class:chip--picked={on}
                      aria-pressed={on}
                      onclick={() => toggleMember(line, p.userId)}
                    >
                      <Avatar name={p.name} me={p.userId === meId} />{p.userId === meId ? 'You' : p.name}
                    </button>
                  {/each}
                  {#if typingFor !== line.itemId}
                    <button type="button" class="chip chip--pick chip--addp" onclick={() => ((typingFor = line.itemId), (nameHint = null))}>
                      <Icon name="plus" size={14} />Add person
                    </button>
                  {/if}
                </div>
                {#if typingFor === line.itemId}
                  <div class="field">
                    <label class="flbl" for="add-person-{line.itemId}">Their name</label>
                    <input
                      id="add-person-{line.itemId}"
                      class="inp"
                      type="text"
                      maxlength="40"
                      enterkeyhint="done"
                      bind:value={draftName}
                      onkeydown={(e) => e.key === 'Enter' && addPerson(line)}
                    />
                    <div class="chips">
                      <button type="button" class="chip chip--pick" aria-busy={store.busy} onclick={() => addPerson(line)}>Add them</button>
                      <button type="button" class="chip chip--pick" onclick={() => ((typingFor = null), (draftName = ''), (nameHint = null))}>Cancel</button>
                    </div>
                    {#if nameHint}<div class="note note--amber" role="alert">{nameHint}</div>{/if}
                  </div>
                {/if}
                <div class="arow">
                  <span class="res">{resultLine(line)}</span>
                  {#if members.length < people.length}
                    <button type="button" class="link link--sm" onclick={() => setMembers(line, people.map((p) => p.userId))}>Everyone</button>
                  {/if}
                </div>
              {/if}
            </div>
          {/if}
        </div>
      {/each}
    </div>

    {#if store.bill}
      <button type="button" class="btn btn--ghost addmiss" onclick={() => (adding = true)}>
        <Icon name="plus" size={18} />Add something that's missing
      </button>
    {/if}

    <!--
      What changed, and the way to take it back (§2.7). This is NOT prose in the claim list: the rule
      there is chips only, and this is a separate section below the lines that renders on the minority
      of bills where anyone edited anything.

      **Anyone on the bill may undo**, not just the person who did it and not just the payer. An undo is
      itself an attributed entry here, and undoing something already undone does nothing, so the log is
      the tiebreak. A rights hierarchy would re-import the adjudication the approval gate used to be.
    -->
    {#if store.changes.length > 0}
      <div class="changes">
        <div class="k">Changes to this bill</div>
        {#each store.changes as change (change.id)}
          <div class="chg" class:chg--done={!change.live}>
            <div class="grow">
              <span class="lbl">{change.mine ? 'You' : change.byName} {verb(change.kind)} {change.label}</span
              >
              <div class="meta">
                {#if change.live}
                  {#if change.deltaSubunits !== 0}
                    {change.deltaSubunits > 0 ? '+' : '−'}<span class="mono"
                      >{amount(Math.abs(change.deltaSubunits), store.currency)}</span
                    > on the bill
                  {:else}
                    No change to the total
                  {/if}
                {:else}
                  Undone by {change.undoneByName}
                {/if}
              </div>
            </div>
            {#if change.live}
              <button type="button" class="link" onclick={() => store.undoChange(change.id)}>Undo</button>
            {/if}
          </div>
        {/each}
      </div>
    {/if}

    {#if hint}
      <div class="note note--amber" role="alert" style="margin-top:14px">{hint}</div>
    {/if}
  </div>

  {#if store.bill}
  <div class="dock">
    <!-- In the dock, not at the top: the guest is wherever the tap was, usually scrolled down. -->
    {#if store.error && store.failedSave && !sheetOpen}
      <div class="dock-err"><ErrorBanner message={store.error} onretry={() => store.retrySave()} /></div>
    {/if}
    {#if store.repairUndo && !servingsId}
      <div class="repair-toast" role="status">{store.repairUndo.message}<button onclick={() => store.undoRepair()}>Undo</button></div>
    {/if}
    <div class="dockrow">
      <span class="k">Your total so far<SaveStatus saving={store.saving} /></span>
      <span class="v mono">{money(store.myTotalSubunits, store.currency)}</span>
    </div>
    <button type="button" class="btn" aria-busy={store.busy} onclick={finish}>I'm done</button>
  </div>
  {/if}
</div>

{#if servingsId}
  <ServingsSheet {store} itemId={servingsId} onclose={() => (servingsId = null)} />
{/if}
{#if adding}
  <AddItemSheet {store} onclose={() => (adding = false)} />
{/if}

{#if editingBill}
  <BillDetails claim={store} onclose={() => (editingBill = false)} />
{/if}

<style>
  .ctop {
    display: flex;
    justify-content: flex-end;
  }
  .ctitle {
    margin-top: 10px;
    font-size: 27px;
    font-weight: 700;
    letter-spacing: -0.015em;
    line-height: 1.2;
  }
  .k-sec {
    display: flex;
    justify-content: space-between;
    margin: 22px 2px 10px;
    font-size: 14px;
    font-weight: 700;
    letter-spacing: 0.06em;
    text-transform: uppercase;
    color: var(--ink);
  }
  .cards {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin-bottom: 12px;
  }
  /* The app's AccordionCard: 13px radius, hairline border, blue 1.5px border while open, surface once done. */
  .acard {
    border: 1px solid var(--border);
    border-radius: 14px;
    background: var(--page);
  }
  .acard--wait {
    min-height: 56px;
    padding: 0 14px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    animation: wait 1.2s ease-in-out infinite alternate;
  }
  .acard--wait span {
    width: 45%;
    height: 14px;
    border-radius: 7px;
    background: var(--border);
  }
  .acard--wait span + span {
    width: 56px;
  }
  @keyframes wait {
    to {
      opacity: 0.55;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .acard--wait {
      animation: none;
    }
  }
  .sr {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .acard--open {
    border: 1.5px solid var(--blue);
  }
  .acard--done {
    background: var(--surface);
    --ring: var(--surface);
  }
  .ahead {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 56px;
    padding: 14px 12px;
    background: none;
    border: none;
    font: inherit;
    color: inherit;
    text-align: left;
    cursor: pointer;
  }
  .grow {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  .albl,
  .asub {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .albl {
    font-size: 17px;
    font-weight: 600;
    color: var(--ink);
  }
  .asub {
    margin-top: 2px;
    font-size: 15px;
    color: var(--ink-2);
  }
  .asub--need {
    color: var(--amber);
    font-weight: 500;
  }
  .asub--over { white-space:normal; overflow:visible; display:block; }
  .over-warning { display:flex; align-items:center; gap:8px; margin:0 12px 12px; width:calc(100% - 24px); padding:8px; border:0; border-radius:9px; background:var(--amber-tint); color:var(--ink); text-align:left; font:inherit; cursor:pointer; }
  .over-warning svg { color:var(--amber); flex:none; }
  .warning-copy { font-size:13px; line-height:18px; max-height:36px; overflow:hidden; flex:1; }
  .fix { color:var(--blue); font-weight:600; white-space:nowrap; }
  .repair-toast { display:flex; align-items:center; justify-content:space-between; gap:8px; background:var(--ink); color:var(--page); padding:10px 14px; border-radius:12px; }
  .repair-toast button { background:none; border:0; color:inherit; font:inherit; font-weight:700; padding:6px; cursor:pointer; }
  .mark {
    flex: none;
    width: 30px;
    height: 30px;
    border-radius: 50%;
    border: 1.5px solid var(--border-strong);
    background: var(--page);
    display: grid;
    place-items: center;
    font: 600 13px var(--mono);
    color: var(--ink-2);
  }
  .mark--on {
    background: var(--blue);
    border-color: var(--blue);
    color: #fff;
  }
  .aamt {
    flex: none;
    font-size: 17px;
    color: var(--ink);
  }
  .chev {
    flex: none;
    color: var(--ink-2);
  }
  .chev--up {
    transform: rotate(180deg);
  }
  .abody {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 0 14px 14px;
  }
  .abody .k {
    font-size: 15px;
    font-weight: 600;
    color: var(--ink);
  }
  .abody .chips {
    margin: 0;
    gap: 8px;
  }
  .abody .chip--pick {
    min-height: 44px;
    padding: 0 14px 0 7px;
    font-size: 16px;
    gap: 7px;
  }
  .abody .field {
    margin: 0;
  }
  /* "2 of 4 servings assigned ›": the entry into the servings sheet. */
  .srow {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 100%;
    min-height: 48px;
    padding: 11px 14px;
    border: none;
    border-radius: 11px;
    background: var(--surface);
    color: var(--ink-3);
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .srow-t {
    flex: 1;
    font-size: 16px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .srow-t--warn {
    color: var(--amber);
  }
  .abody .chip--addp {
    background: var(--surface);
    color: var(--ink);
    font-weight: 500;
    padding: 0 14px;
    gap: 6px;
  }
  .arow {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .res {
    flex: 1;
    font-size: 15px;
    color: var(--ink-2);
  }
  .link--sm {
    font-size: 15px;
    padding: 4px 6px;
    min-height: 44px;
  }
  .addmiss {
    margin-top: 14px;
    min-height: 52px;
    border-radius: 26px;
  }

  .changes {
    margin-top: 18px;
  }
  .changes > .k {
    font-size: 15px;
    font-weight: 600;
    color: var(--ink-3);
    margin-bottom: 6px;
  }
  .chg {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 9px 0;
    border-top: 1px solid var(--border);
  }
  /* An undone change stays on screen: a mis-tap that vanished would be worse than one that is legible. */
  .chg--done .lbl {
    text-decoration: line-through;
    color: var(--ink-3);
  }
  .chg .lbl {
    font-size: 15px;
  }
  .chg .meta {
    font-size: 14px;
    color: var(--ink-2);
  }
  .dock-err {
    margin-bottom: 11px;
  }
</style>
