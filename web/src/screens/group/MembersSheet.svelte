<script lang="ts">
  /**
   * The app's Members sheet (`MembersSheet.kt`), "Add by name" page only: a guest has no invite or QR
   * page to offer, because they got here through the group's link themselves. The name goes in as a
   * placeholder the person can claim later, the same as the app's add-by-name.
   *
   * Like the app, the field keeps focus after each add, and a name already in the group is said, not added.
   */
  import Sheet from '../../components/Sheet.svelte';
  import Avatar from '../../components/Avatar.svelte';
  import type { GroupStore } from '../../lib/group.svelte.ts';

  interface Props {
    store: GroupStore;
    onclose: () => void;
  }

  const { store, onclose }: Props = $props();

  let name = $state('');
  let note = $state<{ text: string; ok: boolean } | null>(null);
  let added = $state<string[]>([]);
  let field = $state<HTMLInputElement | null>(null);

  const members = $derived(store.view?.members ?? []);
  const ordered = $derived([
    ...added.map((id) => members.find((m) => m.userId === id)).filter((m) => m !== undefined),
    ...members.filter((m) => !added.includes(m.userId)),
  ]);
  const typed = $derived(name.trim().replace(/\s+/g, ' ').toLowerCase());
  /** EvNameMatches: whoever in the group starts with what is typed. */
  const matches = $derived(
    typed ? members.filter((m) => m.userId !== store.me && m.name.toLowerCase().startsWith(typed)) : [],
  );

  // The sheet focuses its own panel once mounted, after this component's effects run, so wait a tick.
  $effect(() => {
    const t = setTimeout(() => field?.focus(), 30);
    return () => clearTimeout(t);
  });

  async function add() {
    const clean = name.trim().replace(/\s+/g, ' ');
    if (!clean) {
      note = { text: 'Type their name first.', ok: false };
      field?.focus();
      return;
    }
    const clash = members.find((m) => m.name.toLowerCase() === clean.toLowerCase());
    if (clash) {
      note = { text: `${clash.name} is already in this group. Add a last name or initial for someone else.`, ok: false };
      field?.focus();
      return;
    }
    const before = new Set(members.map((m) => m.userId));
    const problem = await store.addMember(clean);
    if (problem) {
      note = { text: problem, ok: false };
    } else {
      const fresh = (store.view?.members ?? []).find((m) => !before.has(m.userId));
      if (fresh) added = [fresh.userId, ...added];
      note = { text: `${clean} has been added to the group`, ok: true };
      name = '';
    }
    field?.focus();
  }
</script>

<Sheet title="Add new member" sub="They can claim their name later." {onclose}>
  <div class="ms">
    <div class="ms-row">
      <input
        bind:this={field}
        class="inp"
        type="text"
        maxlength="40"
        placeholder="Their name"
        aria-label="Their name"
        autocomplete="off"
        bind:value={name}
        onkeydown={(e) => e.key === 'Enter' && (e.preventDefault(), void add())}
      />
      <button type="button" class="btn btn--sm ms-add" aria-busy={store.busy} onclick={add}>Add</button>
    </div>
    {#if note}<div class="note" class:note--green={note.ok} class:note--amber={!note.ok} role="status">{note.text}</div>{/if}
    {#if matches.length > 0}
      <div class="ms-cap">Already in this group</div>
      <div class="evcard">
        {#each matches as m (m.userId)}
          <div class="ms-m hair"><Avatar name={m.name} size="sm" /><span class="grow">{m.name}</span><span class="tag">In group</span></div>
        {/each}
      </div>
    {/if}
    <div class="ms-cap">In this group</div>
    <div class="evcard ms-list">
      {#each ordered as m (m.userId)}
        <div class="ms-m hair" class:ms-new={added.includes(m.userId)}>
          <Avatar name={m.name} me={m.userId === store.me} size="sm" />
          <span class="grow">{m.userId === store.me ? `${m.name} (you)` : m.name}</span>
        </div>
      {/each}
    </div>
  </div>
</Sheet>

<style>
  .ms {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .ms-row {
    display: flex;
    gap: 8px;
    align-items: center;
  }
  .ms-add {
    flex: none;
    width: auto;
    min-height: 48px;
    padding: 0 18px;
  }
  .ms-cap {
    margin: 8px 4px 0;
    font-size: 13px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .ms-list {
    max-height: 40vh;
    overflow-y: auto;
  }
  .ms-m {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 11px 14px;
    font-size: 15px;
  }
  .ms-m:first-child {
    border-top: none;
  }
  .ms-new {
    background: var(--green-tint);
  }
</style>
