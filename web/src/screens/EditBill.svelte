<script lang="ts">
  import { flushSync, untrack } from 'svelte';
  import Screen from '../components/Screen.svelte';
  import PaymentsInTheWaySheet from '../components/PaymentsInTheWaySheet.svelte';
  import Sheet from '../components/Sheet.svelte';
  import Icon from '../components/Icon.svelte';
  import Avatar from '../components/Avatar.svelte';
  import { CATEGORY_LIST } from '../lib/category.ts';
  import { amount, money, parseAmount } from '../lib/format.ts';
  import type { BlockingPayment, BillEditCurrent, BillEditRequest, BillChargeFields } from '../lib/api.ts';
  import { appendOrReuseLine, applyBillDraft, billSnapshot, buildBillEdit, CHARGE_FIELDS, DETAIL_FIELDS, draftLine, FIELD_LABELS, focusAddedLine, hasBillEdits, lineTotal, priceChanged, quantityChange, rebaseBillEdit, type ConflictChoices, type DraftLine } from '../lib/billEditing.ts';
  import type { ClaimStore } from '../lib/store.svelte.ts';

  const { store, onclose, onsaved }: { store: ClaimStore; onclose: () => void; onsaved: () => void } = $props();
  const currency = untrack(() => store.currency);
  let base = $state.raw<BillEditCurrent>(untrack(() => {
    const snapshot = billSnapshot(store.bill!);
    const previous = store.details?.expenses.find(e => e.id === store.bill?.expense.id);
    if (!snapshot.details.date && previous) {
      snapshot.details.date = previous.date;
      snapshot.details.categoryId = previous.categoryId;
    }
    return snapshot;
  }));
  let details = $state({ ...untrack(() => base.details) });
  let rows = $state<DraftLine[]>(untrack(() => base.lines.map(l => draftLine(l, currency))));
  function chargeTexts(charges: BillChargeFields) {
    return Object.fromEntries(CHARGE_FIELDS.map(k => [k, amount(charges[k], currency)])) as Record<keyof BillChargeFields, string>;
  }
  let charges = $state(untrack(() => chargeTexts(base.charges)));
  let hint = $state('');
  let failure = $state('');
  let removing = $state<string | null>(null);
  let picker = $state<'category' | 'payer' | 'name' | null>(null);
  let stale = $state.raw<{ request: BillEditRequest; current: BillEditCurrent; message: string } | null>(null);
  let choices = $state<ConflictChoices>({});
  let busy = $state(false);
  // Retain the exact request after an ambiguous failure. The fields stay on screen until its outcome is known.
  let retry = $state.raw<BillEditRequest | null>(null);
  // An edit that needs payments removed first, while its sheet is open.
  let held = $state.raw<{ request: BillEditRequest; payments: BlockingPayment[] } | null>(null);
  let form = $state<HTMLElement>();
  function showTop() { requestAnimationFrame(() => form?.parentElement?.scrollTo({ top: 0 })); }
  let addButton = $state<HTMLButtonElement>();
  const review = $derived(stale ? rebaseBillEdit(stale.request, stale.current, choices) : null);
  const allConflicts = $derived(stale ? rebaseBillEdit(stale.request, stale.current).conflicts : []);
  const locked = $derived(busy || !!retry || !!stale || !!store.editNotice || ['EXPIRED', 'GONE', 'CLAIMED_ELSEWHERE'].includes(failure));
  const subtotal = $derived(rows.filter(r => !r.removed).reduce((n, r) => n + (lineTotal(r, currency) ?? 0), 0));
  const billTotal = $derived(subtotal + CHARGE_FIELDS.reduce((n, k) => n + (k === 'discount' ? -1 : 1) * (parseAmount(charges[k], currency) ?? 0), 0));
  const removal = $derived(rows.find(r => r.key === removing));
  const name = (id: string | null) => id === store.identity?.userId ? 'You' : store.peopleOnBill.find(p => p.userId === id)?.name ?? 'Someone';
  const newKey = () => crypto.randomUUID();

  $effect(() => {
    const owner = store;
    owner.editingMoney = true;
    return () => { owner.editingMoney = false; };
  });
  $effect(() => {
    const screen = form?.closest<HTMLElement>('.screen');
    const viewport = window.visualViewport;
    if (!screen || !viewport) return;
    const fit = () => {
      const keyboard = viewport.height < window.innerHeight - 100;
      screen.style.top = keyboard ? viewport.offsetTop + 'px' : '';
      screen.style.height = keyboard ? viewport.height + 'px' : '';
      screen.style.bottom = keyboard ? 'auto' : '';
    };
    viewport.addEventListener('resize', fit);
    viewport.addEventListener('scroll', fit);
    fit();
    return () => {
      viewport.removeEventListener('resize', fit);
      viewport.removeEventListener('scroll', fit);
    };
  });

  function addRow() {
    let key = '';
    flushSync(() => { key = appendOrReuseLine(rows, newKey); });
    const row = [...(form?.querySelectorAll<HTMLElement>('[data-item-key]') ?? [])].find(r => r.dataset.itemKey === key);
    const input = row?.querySelector<HTMLInputElement>('input');
    if (input && row && addButton) focusAddedLine(input, row, addButton);
  }

  function remove(row: DraftLine) {
    if (row.itemId) removing = row.key;
    else rows = rows.filter(r => r.key !== row.key);
  }
  function step(row: DraftLine, delta: number) {
    if (quantityChange(row, delta, currency) === 'remove') remove(row);
  }
  function holders(row: DraftLine): string[] {
    return [...new Set(store.lines.find(l => l.itemId === row.itemId)?.slots.flat() ?? [])];
  }
  function removeEffect(row: DraftLine) {
    const people = holders(row);
    if (!people.length) return '';
    if (people.length > 1) return ' and off their totals';
    return people[0] === store.identity?.userId ? ' and off your total' : " and off " + name(people[0]) + "'s total";
  }

  function makeRequest(): BillEditRequest | null {
    if (!details.title.trim()) { hint = 'Give the bill a title.'; return null; }
    if (!details.date) { hint = 'Choose the date of the bill.'; return null; }
    if (!details.payerId) { hint = 'Choose who paid.'; return null; }
    for (const row of rows.filter(r => !r.removed)) {
      if (!row.label.trim()) { hint = 'Give each item a name.'; return null; }
      if (!Number.isSafeInteger(row.quantity) || row.quantity < 1 || lineTotal(row, currency) === null) {
        hint = 'Add what each item cost.'; return null;
      }
    }
    const values = {} as BillChargeFields;
    for (const key of CHARGE_FIELDS) {
      const value = parseAmount(charges[key] || '0', currency);
      if (value === null || value < 0) { hint = 'Check ' + FIELD_LABELS[key].toLowerCase() + '.'; return null; }
      values[key] = value;
    }
    if (!Number.isSafeInteger(billTotal) || billTotal < 0) { hint = 'Check the bill total and discount.'; return null; }
    return buildBillEdit(base, { ...details, title: details.title.trim() }, values, rows, currency);
  }

  function displayValue(key: string, value: string | number | null) {
    if (key.endsWith('payerId')) return name(value as string | null);
    if (key.endsWith('categoryId')) return CATEGORY_LIST.find(c => c.id === value)?.label ?? 'Other';
    if (typeof value === 'number' && (key.startsWith('charges.') || key.endsWith('lineTotalSubunits'))) return money(value, currency);
    return String(value ?? 'None');
  }
  function acceptReview() {
    if (!stale || !review || review.conflicts.length) return;
    base = stale.current;
    const next = applyBillDraft(base, review.edit, currency, newKey);
    // Preserve the last-typed price driver where the rebased amount and quantity still match.
    const newRows = rows.filter(r => !r.itemId && !r.removed);
    let added = 0;
    for (const row of next.rows) {
      const old = row.itemId ? rows.find(r => r.itemId === row.itemId) : newRows[added++];
      if (old?.driver === 'each' && old.quantity === row.quantity && lineTotal(old, currency) === lineTotal(row, currency)) {
        row.driver = 'each';
        row.each = old.each;
      }
    }
    details = next.details;
    charges = chargeTexts(next.charges);
    rows = next.rows;
    stale = null;
    choices = {};
  }

  async function save() {
    if (busy || store.editNotice || ['EXPIRED', 'GONE', 'CLAIMED_ELSEWHERE', 'SESSION_REQUIRED'].includes(failure)) return;
    if (stale) {
      if (review?.conflicts.length) { hint = 'Choose which changes to keep first.'; return; }
      acceptReview();
    }
    const request = retry ?? makeRequest();
    if (!request) return;
    if (!hasBillEdits(request)) { onsaved(); return; }
    await send(request);
  }

  async function removeAndSave() {
    if (!held || busy || !held.request.details?.payerId) return;
    const { request, payments } = held;
    held = null;
    const payerId = { ...request.details!.payerId!, voidPaymentIds: payments.flatMap(p => p.ids) };
    await send({ ...request, details: { ...request.details, payerId } });
  }

  async function send(request: BillEditRequest) {
    hint = '';
    failure = '';
    busy = true;
    const answer = await store.saveBillEdit(request);
    busy = false;
    if (answer.ok) { retry = null; onsaved(); return; }
    if (answer.reason === 'PAYMENTS' && 'payments' in answer) {
      retry = null;
      held = { request, payments: answer.payments };
      return;
    }
    if (answer.reason === 'STALE' && 'current' in answer && answer.current) {
      retry = null;
      const current = answer.current;
      const changes = [
        ...DETAIL_FIELDS.filter(k => base.details[k] !== current.details[k]).map(k => FIELD_LABELS[k]),
        ...CHARGE_FIELDS.filter(k => base.charges[k] !== current.charges[k]).map(k => FIELD_LABELS[k]),
        ...current.lines.filter(l => {
          const old = base.lines.find(b => b.itemId === l.itemId);
          return !old || old.label !== l.label || old.quantity !== l.quantity || old.lineTotalSubunits !== l.lineTotalSubunits;
        }).map(l => l.label),
        ...base.lines.filter(l => !current.lines.some(c => c.itemId === l.itemId)).map(l => l.label),
      ];
      stale = { request, current, message: (current.actorName ?? 'Someone else') + ' changed this bill while you were editing.' + (changes.length ? ' ' + changes.join(', ') : '') };
      choices = {};
      showTop();
      if (!review?.conflicts.length) {
        const message = stale.message;
        acceptReview();
        hint = message + ' Your other edits are kept. Check the total, then save.';
      }
      return;
    }
    failure = answer.reason;
    if (['INVALID', 'NOT_A_MEMBER', 'UNSUPPORTED'].includes(failure)) {
      hint = failure === 'NOT_A_MEMBER' ? 'Choose someone on this bill as the payer.' : 'Check your edits and try again.';
      failure = 'REFUSED';
    }
    showTop();
    retry = ['NETWORK', 'BACKEND', 'SESSION_REQUIRED'].includes(failure) ? request : null;
  }

  async function reidentify() {
    picker = null;
    busy = true;
    const ok = await store.pickEditNameAgain();
    busy = false;
    if (ok) { failure = ''; await save(); }
    else hint = "Couldn't pick your name. Try again.";
  }
</script>

<Screen title="Edit bill" onback={() => { if (picker || removing) { picker = null; removing = null; } else if (!busy) onclose(); }}>
  {#snippet action()}
    <button class="link save-top" type="button" aria-busy={busy} onclick={save}>{busy ? 'Saving…' : 'Save'}</button>
  {/snippet}
  {#if stale}
    <div class="note note--blue" role="status">
      <b>{stale.message}</b>
      {#each allConflicts as c (c.key)}
        <div class="conflict">
          <b>{c.label}. Which one stays?</b>
          <div class="two">
            <button class="btn btn--ghost" class:selected={choices[c.key] === 'theirs'} aria-pressed={choices[c.key] === 'theirs'} onclick={() => choices[c.key] = 'theirs'}>Use theirs<br />{displayValue(c.key, c.theirs)}</button>
            <button class="btn btn--ghost" class:selected={choices[c.key] === 'mine'} aria-pressed={choices[c.key] === 'mine'} onclick={() => choices[c.key] = 'mine'}>Keep mine<br />{displayValue(c.key, c.mine)}</button>
          </div>
        </div>
      {/each}
      {#if !review?.conflicts.length}
        <p>Your other edits are kept. Check the total, then save.</p>
        <button class="btn btn--ghost" onclick={acceptReview}>Review changes</button>
      {/if}
    </div>
  {/if}
  {#if failure || store.editNotice}
    <div class="note note--red" role="alert">
      {#if failure === 'SESSION_REQUIRED'}
        <b>Your session on this bill ended.</b><p>Nothing was saved. Pick your name again and your edits go through on the latest bill.</p>
        <button class="btn btn--ghost" onclick={() => picker = 'name'}>Pick my name again</button>
      {:else if failure === 'EXPIRED' || failure === 'GONE' || store.editNotice}
        <b>{store.editNotice ?? (failure === 'EXPIRED' ? 'This bill link has expired.' : 'This bill link no longer works.')}</b><p>Your edits are still here.</p>
      {:else if failure === 'CLAIMED_ELSEWHERE'}
        <b>Edit this bill in the app.</b><p>Your name is now linked to an Evenly account.</p>
      {:else if failure === 'SERVINGS'}
        <b>Some servings didn't save.</b><p>Go back to the bill and try those again.</p>
      {:else if failure === 'REFUSED'}
        <b>Couldn't save. Nothing changed yet.</b><p>Check your edits and try again.</p>
      {:else}
        <b>Couldn't save. Nothing changed yet.</b><p>Your edits are still here. Check your connection and tap Save again.</p>
      {/if}
    </div>
  {/if}

  <div class="editor" bind:this={form} inert={picker !== null || removing !== null}>
    <fieldset disabled={locked}>
      <div class="two title-row">
        <label>Title<input class="inp" bind:value={details.title} maxlength="80" /></label>
        <label>Date<input class="inp" type="date" bind:value={details.date} /></label>
      </div>
      <div class="two">
        <div><span class="lab">Category</span><button class="choice" onclick={() => picker = 'category'}>{CATEGORY_LIST.find(c => c.id === details.categoryId)?.label ?? 'Other'} <Icon name="chevD" size={18}/></button></div>
        <div><span class="lab">Paid by</span><button class="choice" onclick={() => picker = 'payer'}><Avatar name={name(details.payerId)} />{name(details.payerId)}<Icon name="chevD" size={18}/></button></div>
      </div>
      <div class="section-label">Items <span>{rows.filter(r => !r.removed).length} · prices in {currency}</span></div>
      <div class="evcard">
        {#each rows as row (row.key)}
          <div class="item" data-item-key={row.key}>
            {#if row.removed}
              <div class="removed"><span><s>{row.label}</s> · removed when you save</span><button class="link" onclick={() => row.removed = false}>Keep it</button></div>
            {:else}
              {@const people = holders(row)}
              {@const assigned = store.lines.find(l => l.itemId === row.itemId)?.assigned ?? 0}
              <div class="item-name"><input class="inp" aria-label="Item name" placeholder="Item name" maxlength="80" bind:value={row.label} /><button class="icon-button" aria-label={'Remove ' + (row.label || 'this item')} onclick={() => remove(row)}><Icon name="trash" /></button></div>
              <div class="prices">
                <div><span class="lab">Qty</span><div class="stepper"><button aria-label="One fewer" onclick={() => step(row, -1)}><Icon name="minus" size={16}/></button><b class="mono">{row.quantity}</b><button aria-label="One more" onclick={() => step(row, 1)}><Icon name="plus" size={16}/></button></div></div>
                <label>each<input class="inp mono" class:driver={row.driver === 'each'} inputmode="decimal" placeholder="0.00" value={row.each} oninput={e => priceChanged(row, 'each', e.currentTarget.value, currency)} /></label>
                <label>total<input class="inp mono" class:driver={row.driver === 'total'} inputmode="decimal" placeholder="0.00" value={row.total} oninput={e => priceChanged(row, 'total', e.currentTarget.value, currency)} /></label>
              </div>
              <div class="who">{!row.itemId ? 'New item · nobody on it yet' : people.length ? 'On it: ' + people.map(name).join(', ') : 'Nobody on it yet'}</div>
              {#if row.quantity < assigned}<div class="note note--amber"><b>{assigned} servings are assigned.</b> After you save, you'll choose which {assigned - row.quantity === 1 ? 'serving' : 'servings'} to take off.</div>{/if}
            {/if}
          </div>
        {/each}
      </div>
      <button class="btn btn--ghost" bind:this={addButton} onclick={addRow}><Icon name="plus" size={18}/>Add item</button>
      <div class="section-label">Charges</div>
      <div class="evcard evcard--pad">
        <div class="charge"><span>Subtotal</span><b class="mono">{money(subtotal, currency)}</b></div>
        {#each CHARGE_FIELDS as key}
          <label class="charge"><span>{FIELD_LABELS[key]}{#if key === 'other'}<small>Delivery, deposits, card fees</small>{/if}</span><input class="inp mono" inputmode="decimal" placeholder="0.00" bind:value={charges[key]} /></label>
        {/each}
        <div class="charge total"><span>Bill total</span><b class="mono">{money(billTotal, currency)}</b></div>
      </div>
    </fieldset>
    {#if hint}<div class="note note--amber" role="alert">{hint}</div>{/if}
    <button class="btn" aria-busy={busy} onclick={save}>Save changes</button>
  </div>
</Screen>

{#if held?.request.details?.payerId?.value}
  <PaymentsInTheWaySheet payments={held.payments} newPayer={held.request.details.payerId.value} me={store.identity?.userId ?? null}
    nameOf={id => store.peopleOnBill.find(p => p.userId === id)?.name ?? 'Someone'} onconfirm={removeAndSave} onclose={() => held = null} />
{:else if removal}
  <Sheet title={'Remove ' + removal.label + '?'} onclose={() => removing = null}>
    <p class="sheet-sub">Removing it takes <span class="mono">{money(lineTotal(removal, currency) ?? 0, currency)}</span> off the bill{removeEffect(removal)}.</p>
    <button class="btn btn--danger" onclick={() => { removal.removed = true; removing = null; }}>Remove {removal.label}</button>
    <button class="btn btn--text" onclick={() => removing = null}>Keep it</button>
  </Sheet>
{:else if picker === 'category'}
  <Sheet title="Category" onclose={() => picker = null}>
    {#each CATEGORY_LIST as c}<button class="pick-row" onclick={() => { details.categoryId = c.id; picker = null; }}>{c.label}{#if details.categoryId === c.id}<Icon name="check" />{/if}</button>{/each}
  </Sheet>
{:else if picker === 'payer'}
  <Sheet title="Who paid?" sub="Anyone on this bill" onclose={() => picker = null}>
    {#each store.peopleOnBill as p}<button class="pick-row" onclick={() => { details.payerId = p.userId; picker = null; }}><Avatar name={p.name} />{name(p.userId)}{#if details.payerId === p.userId}<Icon name="check" />{/if}</button>{/each}
  </Sheet>
{:else if picker === 'name'}
  <Sheet title="Who are you?" onclose={() => picker = null}>
    <button class="btn" onclick={reidentify}>{store.identity?.name ?? 'Pick my name again'}</button>
  </Sheet>
{/if}

<style>
  .editor { display: grid; gap: 14px; }
  fieldset { border: 0; margin: 0; padding: 0; min-width: 0; display: grid; gap: 14px; }
  .two { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; min-width: 0; }
  .title-row { grid-template-columns: 1fr minmax(150px, 42%); }
  label, .lab { font-size: 15px; color: var(--ink-2); font-weight: 600; display: block; min-width: 0; }
  .inp { width: 100%; min-width: 0; margin-top: 4px; }
  .choice, .pick-row { display: flex; align-items: center; gap: 8px; width: 100%; min-height: 44px; background: var(--surface); color: var(--ink); border: 1px solid var(--border); border-radius: 12px; padding: 8px; font: inherit; text-align: left; }
  .choice :global(svg), .pick-row :global(svg) { margin-left: auto; flex: none; }
  .pick-row { border: none; border-bottom: 1px solid var(--border); border-radius: 0; }
  .section-label { font-size: 16px; font-weight: 700; display: flex; justify-content: space-between; align-items: center; }
  .section-label span { font-size: 15px; color: var(--ink-2); font-weight: 400; }
  .item { padding: 12px; display: grid; gap: 8px; scroll-margin-bottom: 70px; }
  .item + .item { border-top: 1px solid var(--border); }
  .item-name { display: flex; align-items: center; gap: 8px; }
  .icon-button { min-width: 44px; min-height: 44px; display: grid; place-items: center; border: 0; background: transparent; color: var(--ink-2); }
  .prices { display: grid; grid-template-columns: minmax(104px, 1.3fr) minmax(0, 1fr) minmax(0, 1fr); gap: 8px; }
  .stepper { display: flex; align-items: center; justify-content: space-between; min-height: 44px; margin-top: 4px; border: 1px solid var(--border); border-radius: 10px; }
  .stepper button { border: 0; background: transparent; color: var(--blue); min-width: 44px; min-height: 44px; display: grid; place-items: center; }
  .driver { border-color: var(--blue); }
  .who, .removed { color: var(--ink-2); font-size: 15px; }
  .removed { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
  .removed button, .save-top { min-height: 44px; }
  .charge { display: flex; min-height: 50px; align-items: center; justify-content: space-between; gap: 8px; font-size: 16px; color: var(--ink); font-weight: 500; }
  .charge small { display: block; font-size: 15px; color: var(--ink-2); }
  .charge input { max-width: 124px; text-align: end; }
  .total { font-weight: 700; border-top: 1px solid var(--border); margin-top: 8px; }
  .conflict { margin-top: 12px; }
  .conflict .btn { display: block; white-space: normal; height: auto; min-height: 48px; padding: 8px; }
  .conflict .selected { border-color: var(--blue); background: var(--blue-tint-2); }
  .note p { margin: 4px 0; }
</style>
