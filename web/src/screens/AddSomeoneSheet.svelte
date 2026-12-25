<script lang="ts">
  // Mirrors ui/screen/bill/PeoplePickerSheet.kt. Keep the opening line across live bill refreshes.
  import Sheet from '../components/Sheet.svelte';
  import Avatar from '../components/Avatar.svelte';
  import Icon from '../components/Icon.svelte';
  import { servingSnapshot, type LineView } from '../lib/lines.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';
  import { untrack } from 'svelte';

  const { store, line, index, onclose }: {
    store: ClaimStore;
    line: LineView;
    index: number;
    onclose: () => void;
  } = $props();

  const title = $derived(line.quantity > 1 ? `Who had serving ${index + 1}?` : 'Who shared this?');
  const expected = untrack(() => servingSnapshot(line));
  let selected = $state(untrack(() => [...expected.slots[index]]));
  let names = $state<string[]>([]);
  let draft = $state('');
  let saving = $state(false);
  let error = $state('');
  const clean = (name: string) => name.trim().replace(/\s+/g, ' ');
  const key = (name: string) => clean(name).toLowerCase();
  const query = $derived(key(draft));
  const people = $derived(store.pickerPeople);
  const match = $derived(people.find(p => key(p.name) === query));
  const already = $derived(names.find(n => key(n) === query));

  function pick() {
    if (!query) {
      error = 'Type a name first.';
      return;
    }
    if (match) {
      if (!selected.includes(match.userId)) selected.push(match.userId);
    } else if (!already) {
      names.push(clean(draft));
    }
    draft = '';
    error = '';
  }

  async function done() {
    if (saving) return;
    if (store.busy) {
      error = 'Wait for the current save to finish, then tap Done.';
      return;
    }
    if (query) pick();
    saving = true;
    error = '';
    try {
      await store.whenSaved();
      for (const userId of selected) {
        if (store.peopleOnBill.some(p => p.userId === userId)) continue;
        const result = await store.addPerson({ userId });
        if (!result?.ok) {
          error = store.error || 'Someone has left the group. Uncheck them and try again.';
          return;
        }
      }
      for (const name of [...names]) {
        const result = await store.addPerson({ name });
        if (!result?.ok) {
          if (result?.reason === 'NAME_TAKEN') {
            await store.refresh();
            if (result.userId && !store.pickerPeople.some(p => p.userId === result.userId)) {
              error = 'That name is taken. Remove it and add a last initial.';
              return;
            }
            draft = name;
            names = names.filter(n => n !== name);
            error = 'That name is taken. Pick the person or add a last initial.';
          } else {
            error = store.error || 'This group has too many names. Pick someone already here.';
          }
          return;
        }
        names = names.filter(n => n !== name);
        if (!selected.includes(result.userId)) selected.push(result.userId);
      }
      const current = store.lines.find(l => l.itemId === line.itemId);
      if (!current || JSON.stringify(servingSnapshot(current)) !== JSON.stringify(expected)) {
        store.error = 'The servings changed. Check the latest picks and try again.';
      } else {
        const slots = expected.slots.slice();
        slots[index] = [...selected];
        store.setServings(line.itemId, slots, expected);
      }
      onclose();
    } finally {
      saving = false;
    }
  }
</script>

<Sheet {title} showTitle={false} onclose={() => { if (!saving) onclose(); }}>
  <header>
    <h2>{title}</h2>
    <button class="btn" disabled={saving} onclick={done}>{saving ? 'Saving…' : 'Done'}</button>
  </header>
  <form onsubmit={e => { e.preventDefault(); pick(); }}>
    <input class="inp" aria-label="Add a name" placeholder="Add a name" maxlength="40" disabled={saving}
      bind:value={draft} oninput={() => (error = '')} />
    <button class="link" disabled={saving}>Add</button>
  </form>
  {#if error}<p role="alert">{error}</p>{/if}
  {#if match || already}
    <p role="status">{match?.userId === store.identity?.userId && match ? 'That is you.' : `${match?.name ?? already} is already in this group. For someone else, add a last initial.`}</p>
  {/if}
  <div class="roster">
    {#each names.filter(n => key(n).startsWith(query)) as name (name)}
      <button disabled={saving} aria-pressed="true" onclick={() => {
        names = names.filter(n => n !== name);
        draft = '';
        error = '';
      }}>
        <Avatar {name} /><span>{name}</span><b aria-hidden="true">✓</b>
      </button>
    {/each}
    {#each people.filter(p => key(p.name).startsWith(query)) as p (p.userId)}
      {@const me = p.userId === store.identity?.userId}
      {@const checked = selected.includes(p.userId) || match === p}
      <button disabled={saving} aria-pressed={checked} onclick={() => {
        const on = selected.includes(p.userId);
        // Tapping a search result always includes them, as in the app.
        if (!on) selected = [...selected, p.userId];
        else if (!query) selected = selected.filter(id => id !== p.userId);
        draft = '';
        error = '';
      }}>
        <Avatar name={p.name} {me} /><span>{me ? 'You' : p.name}</span><b aria-hidden="true">{checked ? '✓' : ''}</b>
      </button>
    {/each}
    {#if query && !match && !already}
      <button class="new" disabled={saving} onclick={pick}><i aria-hidden="true"><Icon name="plus" size={18} /></i><span>Add "{clean(draft)}"</span></button>
    {/if}
  </div>
</Sheet>

<style>
  header { position:sticky; top:0; background:var(--page); z-index:1; }
  header, form, .roster button { display:flex; align-items:center; gap:10px; }
  h2 { flex:1; margin:0; font-size:18px; }
  .btn { width:auto; min-height:44px; padding:0 20px; margin:0; }
  form { margin:12px 0; }
  input { flex:1; min-width:0; }
  .link { min-height:44px; font-size:16px; }
  p { font-size:15px; color:var(--ink-2); overflow-wrap:anywhere; }
  .roster { border:1px solid var(--border); border-radius:16px; overflow:hidden; }
  .roster button { background:var(--surface); width:100%; min-height:54px; border:0; padding:6px 12px; font:inherit; font-weight:600; color:var(--ink); cursor:pointer; }
  .roster button + button { border-top:1px solid var(--border); }
  .roster .new { color:var(--blue); }
  i { display:grid; place-items:center; width:32px; height:32px; border-radius:50%; background:var(--blue-tint-2); }
  span { flex:1; text-align:left; overflow-wrap:anywhere; }
  b { width:24px; height:24px; border:1px solid var(--border); border-radius:7px; }
  [aria-pressed=true] b { background:var(--blue); color:white; border-color:var(--blue); }
</style>
