<script lang="ts">
  /**
   * The app's Add expense (`AddExpenseScreen.kt`, `DivideSplitBody.kt`, `SplitModeTiles.kt`,
   * `bill/ItemizedExpenseBody.kt`) for a guest, in the app's fixed order: receipt card, Title + Date,
   * Amount, How to split (Evenly · Percentage · By items), who's splitting, Category + Paid by, then the
   * split itself and Save. Save sits in the top bar and at the end, as in the app.
   *
   * By items has no Amount field: the total adds up under the items, and saving goes on to Finish
   * splitting. Editing hides By items (a saved expense can't become a bill in place), and a saved Exact
   * expense opens with a fourth Exact tile so it edits without loss, as the app does.
   *
   * Editing a saved itemized bill is details only (`docs/features/web-claim-edit-expense.md`): title, date,
   * category, who paid, tax and tip. Its lines are edited on the claim page and its split follows the claims.
   *
   * The scan only fills empty fields; nothing is saved until Save. Save stays live and says what is
   * missing on tap; nothing is greyed out without a reason (AGENTS.md §7).
   */
  import { untrack } from 'svelte';
  import Sheet from '../../components/Sheet.svelte';
  import { aiReceiptsAllowed, setAiReceiptsAllowed } from '../../lib/aiConsent.ts';
  import PaymentsInTheWaySheet from '../../components/PaymentsInTheWaySheet.svelte';
  import Screen from '../../components/Screen.svelte';
  import Avatar from '../../components/Avatar.svelte';
  import Icon from '../../components/Icon.svelte';
  import { amount, money, parseAmount, symbol } from '../../lib/format.ts';
  import { category, CATEGORY_LIST, tint } from '../../lib/category.ts';
  import { allocate } from '../../lib/money/allocate.ts';
  import type { GroupStore } from '../../lib/group.svelte.ts';
  import type { BlockingPayment, ExpenseEdit, GroupExpense, PersonIn } from '../../lib/api.ts';

  interface Props {
    store: GroupStore;
    /** Set when editing; absent when adding. */
    expense?: GroupExpense;
    onclose: () => void;
    /** [billToken] is set after a By-items save, for Finish splitting. */
    onsaved: (message: string, billToken: string | null, title: string) => void;
  }

  const { store, expense, onclose, onsaved }: Props = $props();

  type Mode = 'EVEN' | 'PERCENT' | 'EXACT' | 'ITEMIZED';
  interface Person {
    key: string;
    userId?: string;
    newName?: string;
    on: boolean;
    exact: string;
    percent: string;
  }
  interface Line {
    label: string;
    qty: number;
    each: string;
    total: string;
    /** The price typed last is the truth; the other one is derived (`EditBillItemUi.driver`). */
    driver: 'each' | 'total';
  }

  // Seeded once, from the expense the form opened on; a background reload must not reset what is typed.
  const initial = untrack(() => expense ?? null);
  let editing = $state(initial);
  const members = untrack(() => store.view?.members ?? []);
  const currency = untrack(() => editing?.currency ?? store.view?.header.baseCurrency ?? 'USD');
  const me = untrack(() => store.me);
  const myName = untrack(() => store.view?.me.name ?? 'You');
  let requestId: string | undefined;

  const today = localDay(new Date());
  let title = $state(initial?.title ?? '');
  let date = $state(initial?.date ?? today);
  let amountText = $state(initial ? amount(initial.amountSubunits, currency) : '');
  let payer = $state(initial?.payerUserId ?? me);
  let categoryId = $state<string | null>(initial?.categoryId ?? null);
  let mode = $state<Mode>(seedMode(initial?.splitMode));
  /** Exact is offered only to an expense saved that way, as the app keeps it for old splits. */
  const legacyExact = initial?.splitMode === 'EXACT';
  /** A saved itemized bill: only its details are edited here. */
  const detailsOnly = initial?.splitMode === 'ITEMIZED';
  let taxText = $state(initial ? amount(initial.taxSubunits ?? 0, currency) : '');
  let tipText = $state(initial ? amount(initial.tipSubunits ?? 0, currency) : '');
  /** Who can be named the payer: anyone on an itemized bill (the server refuses others), else the group. */
  const payerChoices = $derived(detailsOnly ? members.filter((m) => initial?.participantIds.includes(m.userId)) : members);

  function seedMode(m: string | undefined): Mode {
    return m === 'PERCENT' || m === 'EXACT' || m === 'ITEMIZED' ? m : 'EVEN';
  }

  // You first, then the group in join order. Anyone already on the expense but no longer in the group
  // stays listed and ticked: dropping them from the form would silently take them off the bill.
  function seedPeople(from: GroupExpense | null): Person[] {
    const all = [...members.map((m) => m.userId), ...(from?.shares.map((s) => s.userId) ?? [])];
    return [...new Set([me, ...all])]
      .filter((id) => all.includes(id))
      .map((userId) => {
        const share = from?.shares.find((s) => s.userId === userId);
        return {
          key: userId,
          userId,
          on: from ? !!share : true,
          exact: share ? amount(share.owedSubunits, currency) : '',
          percent: share?.percent != null ? String(Math.round(share.percent * 100) / 100) : '',
        };
      });
  }
  let people = $state<Person[]>(seedPeople(initial));
  let lines = $state<Line[]>([{ label: '', qty: 1, each: '', total: '', driver: 'total' }]);
  let newName = $state('');
  let typingName = $state(false);
  let pickingPayer = $state(false);
  let pickingCategory = $state(false);
  let problem = $state<string | null>(null);
  /** Why the last Save failed, shown right above the button the person just tapped. */
  let saveProblem = $state<string | null>(null);
  /** An edit that needs payments removed first, while its sheet is open. */
  let held = $state.raw<{ edit: ExpenseEdit; payments: BlockingPayment[] } | null>(null);
  let saving = $state(false);
  const refreshed = $derived(editing && store.view?.expenses.find((row) => row.id === editing?.id));
  const canReload = $derived(!!saveProblem && !!editing && !!refreshed && refreshed.splitVersion !== editing.splitVersion);

  function useLatest() {
    if (!refreshed) return;
    editing = refreshed;
    title = refreshed.title;
    amountText = amount(refreshed.amountSubunits, currency);
    payer = refreshed.payerUserId ?? me;
    mode = seedMode(refreshed.splitMode);
    people = seedPeople(refreshed);
    date = refreshed.date;
    categoryId = refreshed.categoryId;
    taxText = amount(refreshed.taxSubunits ?? 0, currency);
    tipText = amount(refreshed.tipSubunits ?? 0, currency);
    saveProblem = null;
  }

  /** From an itemized scan: split in proportion to what each person had, like an app-made bill. */
  let extras = $state<{ tax: number; tip: number; gratuity: number; discount: number; other: number } | null>(null);
  let scanNote = $state<string | null>(null);
  let cameraInput = $state<HTMLInputElement | null>(null);
  let photosInput = $state<HTMLInputElement | null>(null);
  let fileInput = $state<HTMLInputElement | null>(null);
  let dateInput = $state<HTMLInputElement | null>(null);

  const extrasTotal = $derived(extras ? extras.tax + extras.tip + extras.gratuity + extras.other - extras.discount : 0);
  const extrasLabel = $derived.by(() => {
    if (!extras) return '';
    const parts: string[] = [];
    if (extras.tax) parts.push(`tax ${money(extras.tax, currency)}`);
    if (extras.tip + extras.gratuity) parts.push(`tip ${money(extras.tip + extras.gratuity, currency)}`);
    if (extras.other) parts.push(`fees ${money(extras.other, currency)}`);
    if (extras.discount) parts.push(`discount -${money(extras.discount, currency)}`);
    return parts.join(', ');
  });

  function localDay(d: Date): string {
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  }

  /** The Date chip: "Today", "Yesterday", else "Nov 20" (`ExpenseDateField.kt`). */
  const dateLabel = $derived.by(() => {
    if (date === today) return 'Today';
    const y = new Date();
    y.setDate(y.getDate() - 1);
    if (date === localDay(y)) return 'Yesterday';
    const d = new Date(`${date}T00:00:00`);
    return Number.isNaN(d.getTime()) ? date : d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
  });

  function openDate() {
    const input = dateInput;
    if (!input) return;
    try {
      input.showPicker();
    } catch {
      input.focus();
      input.click();
    }
  }

  // Receipts go to Claude AI only after a yes (App Review 5.1.2(i), same question as the app).
  let aiAllowed = $state(aiReceiptsAllowed());
  let askingFor = $state<HTMLInputElement | null>(null);

  function scanFrom(input: HTMLInputElement | null) {
    if (aiAllowed) input?.click();
    else askingFor = input;
  }

  function allowAi() {
    const input = askingFor;
    setAiReceiptsAllowed(true);
    aiAllowed = true;
    askingFor = null;
    // Still inside the tap, which browsers require before opening a file picker.
    input?.click();
  }

  function turnOffAi() {
    setAiReceiptsAllowed(false);
    aiAllowed = false;
  }

  async function scanPicked(e: Event) {
    const input = e.currentTarget as HTMLInputElement;
    const files = [...(input.files ?? [])];
    input.value = '';
    if (files.length === 0 || !aiAllowed) return;
    scanNote = null;
    problem = null;
    const res = await store.scan(files, mode === 'ITEMIZED' ? null : 'summary');
    if (res.problem) {
      problem = res.problem;
      return;
    }
    const read = res.receipt ?? res.summary;
    const readCurrency = res.receipt?.currency ?? res.summary?.currency ?? null;
    if (readCurrency && readCurrency !== currency) {
      problem = `That receipt is in ${readCurrency} and this group uses ${currency}. Type the ${currency} amount in.`;
      return;
    }
    if (!title.trim()) title = (res.summary?.short_title ?? read?.merchant_name ?? '').slice(0, 80);
    if (res.receipt) {
      const r = res.receipt;
      lines = r.items.map((i) => ({
        label: i.label,
        qty: Math.max(1, i.quantity),
        total: amount(i.line_total_subunits, currency),
        each: amount(Math.round(i.line_total_subunits / Math.max(1, i.quantity)), currency),
        driver: 'total' as const,
      }));
      const x = { tax: r.tax_subunits, tip: r.tip_subunits, gratuity: r.gratuity_subunits, discount: r.discount_subunits, other: r.other_charges_subunits };
      extras = x.tax + x.tip + x.gratuity + x.discount + x.other > 0 ? x : null;
      scanNote = res.verified ? 'Filled from the receipt. Give it a quick check.' : "Filled from the receipt, but the lines don't add up to its total. Check them against it.";
    } else if (res.summary && res.summary.total_subunits > 0) {
      if (!amountText.trim()) amountText = amount(res.summary.total_subunits, currency);
      scanNote = 'Filled from the receipt. Give it a quick check.';
    } else {
      problem = 'Unable to read receipt. You can fill in the details manually.';
    }
  }

  const chosen = $derived(people.filter((p) => p.on));
  const totalSubunits = $derived(parseAmount(amountText, currency));

  function lineTotal(l: Line): number {
    if (l.driver === 'total') return parseAmount(l.total, currency) ?? 0;
    return (parseAmount(l.each, currency) ?? 0) * l.qty;
  }
  const itemsTotal = $derived(lines.reduce((t, l) => t + lineTotal(l), 0));

  function typedEach(l: Line, raw: string) {
    l.each = raw;
    l.driver = 'each';
    const each = parseAmount(raw, currency);
    l.total = each === null ? '' : amount(each * l.qty, currency);
  }
  function typedTotal(l: Line, raw: string) {
    l.total = raw;
    l.driver = 'total';
    const total = parseAmount(raw, currency);
    l.each = total === null ? '' : amount(Math.round(total / l.qty), currency);
  }
  function setQty(l: Line, qty: number) {
    l.qty = Math.max(1, Math.min(99, qty));
    if (l.driver === 'each') typedEach(l, l.each);
    else typedTotal(l, l.total);
  }

  // --- Percentage: whole numbers, defaulting to an even 34 / 33 / 33 (`evenWholePercents`). ---
  function evenPercents() {
    const n = chosen.length;
    if (n === 0) return;
    const per = Math.floor(100 / n);
    const extra = 100 % n;
    chosen.forEach((p, i) => (p.percent = String(per + (i < extra ? 1 : 0))));
  }
  let percentFor = $state(initial?.splitMode === 'PERCENT' ? chosenKeys() : '');
  function chosenKeys(): string {
    return people
      .filter((p) => p.on)
      .map((p) => p.key)
      .join();
  }
  // Re-spread when Percentage is picked or the people change, as the app does; typed numbers survive otherwise.
  $effect(() => {
    if (mode !== 'PERCENT') return;
    const keys = chosen.map((p) => p.key).join();
    if (keys !== untrack(() => percentFor)) {
      untrack(evenPercents);
      percentFor = keys;
    }
  });
  function cleanPercent(raw: string): string {
    return raw.split('.')[0].replace(/\D/g, '').slice(0, 3).replace(/^0+(?=\d)/, '');
  }
  const percentSum = $derived(chosen.reduce((t, p) => t + (Number(p.percent) || 0), 0));
  const exactTotal = $derived(chosen.reduce((t, p) => t + (parseAmount(p.exact, currency) ?? 0), 0));

  /** What each person comes to, the way the server splits it (`allocate`, ties to the lowest id). */
  const preview = $derived.by(() => {
    const total = totalSubunits ?? 0;
    if (chosen.length === 0 || total <= 0) return new Map<string, number>();
    if (mode === 'PERCENT') {
      const weights = chosen.map((p) => [p.key, Math.round((Number(p.percent) || 0) * 10_000)] as const);
      if (weights.every(([, w]) => w === 0)) return new Map<string, number>();
      return new Map(Object.entries(allocate(total, weights)));
    }
    return new Map(Object.entries(allocate(total, chosen.map((p) => [p.key, 1] as const))));
  });

  function addName() {
    const name = newName.trim().replace(/\s+/g, ' ');
    if (!name) {
      typingName = false;
      return;
    }
    const existing = people.find(
      (p) => (p.userId ? (p.userId === me ? myName : store.names.get(p.userId)) : p.newName)?.toLowerCase() === name.toLowerCase(),
    );
    if (existing) {
      existing.on = true;
      problem = `${name} is already here, so they're ticked.`;
    } else {
      people.push({ key: `new:${name}`, newName: name, on: true, exact: '', percent: '' });
      problem = null;
    }
    newName = '';
    typingName = false;
  }

  const payerName = $derived(payer === me ? myName : store.name(payer));

  function label(p: Person): string {
    if (p.userId === me) return 'You';
    return p.userId ? store.name(p.userId) : (p.newName ?? '');
  }
  function avatarName(p: Person): string {
    return p.userId === me ? myName : label(p);
  }

  function toPeople(): PersonIn[] {
    return chosen.map((p) => {
      const base: PersonIn = p.userId ? { userId: p.userId } : { newName: p.newName };
      if (mode === 'EXACT') base.exactSubunits = parseAmount(p.exact, currency) ?? 0;
      if (mode === 'PERCENT') base.percent = Number(p.percent) || 0;
      return base;
    });
  }

  /** Everything still missing, in the order the guest meets the fields. */
  function missing(total: number | null): string | null {
    if (!title.trim()) return 'Give it a title.';
    if (detailsOnly) {
      const tax = parseAmount(taxText || '0', currency);
      const tip = parseAmount(tipText || '0', currency);
      if (tax === null || tax < 0) return 'Enter the tax as an amount, or 0.';
      if (tip === null || tip < 0) return 'Enter the tip as an amount, or 0.';
      return null;
    }
    if (mode === 'ITEMIZED') {
      if (lines.length === 0 || lines.some((l) => !l.label.trim() || lineTotal(l) <= 0)) {
        return 'Every item needs a name and a price.';
      }
    } else if (total === null || total <= 0) {
      return 'Enter an amount.';
    }
    if (chosen.length === 0) return 'Add at least one participant.';
    if (mode === 'PERCENT' && percentSum !== 100) {
      return percentSum < 100 ? `${100 - percentSum}% left to assign.` : `${percentSum - 100}% over. Bring someone down.`;
    }
    if (mode === 'EXACT' && total !== null && exactTotal !== total) {
      return `The amounts add up to ${money(exactTotal, currency)}, not ${money(total, currency)}.`;
    }
    return null;
  }

  async function save() {
    if (saving || store.busy) return;
    const total = mode === 'ITEMIZED' ? itemsTotal : totalSubunits;
    saveProblem = missing(total);
    if (saveProblem) return;
    saving = true;
    try {
      await commit(total);
    } finally {
      saving = false;
    }
  }

  async function commit(total: number | null) {
    if (!editing) {
      const withExtras = mode === 'ITEMIZED' && extras;
      requestId ??= crypto.randomUUID();
      const res = await store.create({
        requestId,
        title: title.trim(),
        amountSubunits: total ?? 0,
        currency,
        date,
        payerUserId: payer,
        splitMode: mode as 'EVEN' | 'PERCENT' | 'ITEMIZED',
        people: toPeople(),
        categoryId: mode === 'ITEMIZED' ? 'food' : categoryId,
        items:
          mode === 'ITEMIZED'
            ? lines.map((l) => ({ label: l.label.trim(), quantity: l.qty, lineTotalSubunits: lineTotal(l) }))
            : undefined,
        extras: withExtras ? (extras ?? undefined) : undefined,
      });
      if (res.problem) saveProblem = res.problem;
      else onsaved(mode === 'ITEMIZED' ? '' : 'Expense saved', res.billToken, title.trim());
      return;
    }

    const dateChanged = date !== editing.date;
    const categoryChanged = categoryId !== editing.categoryId;
    if (detailsOnly) {
      const tax = parseAmount(taxText || '0', currency) ?? 0;
      const tip = parseAmount(tipText || '0', currency) ?? 0;
      const changed = {
        title: title.trim() !== editing.title ? title.trim() : undefined,
        date: dateChanged ? date : undefined,
        categoryId: categoryChanged && categoryId ? categoryId : undefined,
        payerUserId: payer !== editing.payerUserId ? payer : undefined,
        taxSubunits: tax !== (editing.taxSubunits ?? 0) ? tax : undefined,
        tipSubunits: tip !== (editing.tipSubunits ?? 0) ? tip : undefined,
      };
      if (Object.values(changed).every((v) => v === undefined)) {
        onclose();
        return;
      }
      await send({ expenseId: editing.id, baseSplitVersion: editing.splitVersion, ...changed });
      return;
    }

    const shareKey = (s: { userId: string; owedSubunits: number; percent?: number | null }) =>
      `${s.userId}:${s.owedSubunits}:${s.percent ?? ''}`;
    const before = editing.shares.map(shareKey).sort().join();
    const after = chosen
      .map((p) =>
        mode === 'EXACT'
          ? `${p.userId}:${parseAmount(p.exact, currency)}:`
          : mode === 'PERCENT'
            ? `${p.userId}:${preview.get(p.key) ?? 0}:${Number(p.percent) || 0}`
            : `${p.userId}:${preview.get(p.key) ?? 0}:`,
      )
      .sort()
      .join();
    const moneyChanged =
      total !== editing.amountSubunits ||
      payer !== editing.payerUserId ||
      mode !== editing.splitMode ||
      chosen.some((p) => !p.userId) ||
      after !== before;
    const titleChanged = title.trim() !== editing.title;
    if (!moneyChanged && !titleChanged && !dateChanged && !categoryChanged) {
      onclose();
      return;
    }
    await send({
      expenseId: editing.id,
      baseSplitVersion: editing.splitVersion,
      title: titleChanged ? title.trim() : undefined,
      date: dateChanged ? date : undefined,
      categoryId: categoryChanged && categoryId ? categoryId : undefined,
      ...(moneyChanged
        ? { amountSubunits: total ?? 0, payerUserId: payer ?? undefined, splitMode: mode as 'EVEN' | 'EXACT' | 'PERCENT', people: toPeople() }
        : {}),
    });
  }

  async function send(edit: ExpenseEdit) {
    const res = await store.edit(edit);
    if (res.problem) saveProblem = res.problem;
    else if (res.payments) held = { edit, payments: res.payments };
    else onsaved('Changes saved', null, title.trim());
  }

  async function removeAndSave() {
    if (!held || saving) return;
    const { edit, payments } = held;
    held = null;
    saving = true;
    try {
      await send({ ...edit, voidPaymentIds: payments.flatMap((p) => p.ids) });
    } finally {
      saving = false;
    }
  }

  const saveLabel = $derived(mode === 'ITEMIZED' && !detailsOnly ? 'Save & continue' : 'Save');
  const tiles = $derived<Array<{ mode: Mode; label: string; icon: 'split' | 'percent' | 'food' | 'edit' }>>([
    { mode: 'EVEN', label: 'Evenly', icon: 'split' },
    { mode: 'PERCENT', label: 'Percentage', icon: 'percent' },
    ...(legacyExact ? [{ mode: 'EXACT' as const, label: 'Exact', icon: 'edit' as const }] : []),
    ...(editing ? [] : [{ mode: 'ITEMIZED' as const, label: 'By items', icon: 'food' as const }]),
  ]);
  const cat = $derived(categoryId ? category(categoryId) : null);
</script>

<Screen title={editing ? 'Edit expense' : 'New expense'} nav="back" onback={onclose}>
  {#snippet action()}
    <button type="button" class="tb-save" aria-busy={saving} onclick={save}>Save</button>
  {/snippet}
  <div class="xf">
    {#if !editing}
      <input bind:this={cameraInput} class="xf-file" type="file" accept="image/*" capture="environment" onchange={scanPicked} />
      <input bind:this={photosInput} class="xf-file" type="file" accept="image/*" multiple onchange={scanPicked} />
      <input bind:this={fileInput} class="xf-file" type="file" accept="image/*,application/pdf" multiple onchange={scanPicked} />
      <!-- AddExpenseReceiptCard: three sources, each one tap, no sheet between. -->
      <div class="scan">
        <div class="scan-top">
          <span class="scan-ic"><Icon name="receipt" size={22} /></span>
          <span class="grow">
            <span class="scan-t">{store.busy ? 'Reading the receipt…' : 'Scan a receipt'}</span>
            <span class="spark"><Icon name="sparkle" size={13} />Fills this in for you</span>
          </span>
        </div>
        <div class="srcs">
          <button type="button" disabled={store.busy} onclick={() => scanFrom(cameraInput)}><Icon name="camera" size={22} />Camera</button>
          <button type="button" disabled={store.busy} onclick={() => scanFrom(photosInput)}><Icon name="image" size={22} />Photos</button>
          <button type="button" disabled={store.busy} onclick={() => scanFrom(fileInput)}><Icon name="file" size={22} />File</button>
        </div>
      </div>
      {#if aiAllowed}
        <p class="ai-on">Receipts are read by Claude AI. <button type="button" onclick={turnOffAi}>Turn off</button></p>
      {/if}
      {#if scanNote}<div class="note note--blue">{scanNote}</div>{/if}
    {/if}

    <div class="td">
      <div class="grow">
        <label class="lab" for="xf-title">Title</label>
        <input id="xf-title" class="inp xf-inp" type="text" maxlength="80" placeholder="What was it for?" bind:value={title} />
      </div>
      <div class="datebox">
        <span class="lab">Date</span>
        <button type="button" class="today" onclick={openDate}>{dateLabel}</button>
        <input
          bind:this={dateInput}
          class="xf-date"
          type="date"
          max={today}
          aria-label="Date"
          tabindex="-1"
          bind:value={date}
          onchange={() => (date ||= today)}
        />
      </div>
    </div>

    {#if detailsOnly}
      <!-- Tax and tip split in proportion to what each person had, as on an app-made bill. -->
      <div class="two">
        <div>
          <label class="lab" for="xf-tax">Tax</label>
          <div class="amt">
            <span class="mono amt-sym">{symbol(currency)}</span>
            <input id="xf-tax" class="mono amt-in" type="text" inputmode="decimal" placeholder="0.00" bind:value={taxText} />
          </div>
        </div>
        <div>
          <label class="lab" for="xf-tip">Tip</label>
          <div class="amt">
            <span class="mono amt-sym">{symbol(currency)}</span>
            <input id="xf-tip" class="mono amt-in" type="text" inputmode="decimal" placeholder="0.00" bind:value={tipText} />
          </div>
        </div>
      </div>
      <p class="xf-hint">The items are changed on the bill itself. The total follows them, plus tax and tip.</p>
    {/if}

    {#if mode !== 'ITEMIZED'}
      <div>
        <label class="lab" for="xf-amt">Amount</label>
        <!-- AmountField: symbol, the amount, and the currency chip. A guest can't convert, so it is fixed. -->
        <div class="amt">
          <span class="mono amt-sym">{symbol(currency)}</span>
          <input id="xf-amt" class="mono amt-in" type="text" inputmode="decimal" placeholder="0.00" bind:value={amountText} />
          <span class="cur" title="This group's currency"><Icon name="globe" size={16} />{currency}</span>
        </div>
      </div>
    {/if}

    {#if !detailsOnly}
    <div>
      <span class="lab">How to split</span>
      <div class="tiles" role="radiogroup" aria-label="How to split">
        {#each tiles as t (t.mode)}
          <button type="button" role="radio" aria-checked={mode === t.mode} class:on={mode === t.mode} onclick={() => (mode = t.mode)}>
            <Icon name={t.icon} size={22} />{t.label}
          </button>
        {/each}
      </div>
    </div>

    <div>
      <span class="lab">Who's splitting this?</span>
      <div class="pc">
        {#each people as p (p.key)}
          <button type="button" class="pp" class:on={p.on} aria-pressed={p.on} onclick={() => (p.on = !p.on)}>
            <Avatar name={avatarName(p)} me={p.userId === me} />{label(p)}
            {#if p.on}<Icon name="check" size={16} />{/if}
          </button>
        {/each}
        {#if !typingName}
          <button type="button" class="pp pp--add" onclick={() => (typingName = true)}>
            <span style="color:var(--blue);display:flex"><Icon name="plus" size={16} /></span>Add
          </button>
        {/if}
      </div>
      {#if typingName}
        <div class="xf-new">
          <!-- svelte-ignore a11y_autofocus (opened by the Add chip, so focus is expected) -->
          <input
            class="inp xf-inp"
            type="text"
            maxlength="40"
            placeholder="Their name"
            aria-label="Their name"
            autofocus
            bind:value={newName}
            onkeydown={(e) => e.key === 'Enter' && (e.preventDefault(), addName())}
          />
          <button type="button" class="btn btn--sm xf-newbtn" onclick={addName}>Add</button>
        </div>
      {/if}
    </div>

    {/if}

    <div class="two">
      {#if editing || mode !== 'ITEMIZED'}
        <div>
          <span class="lab">Category</span>
          <button type="button" class="dd" onclick={() => (pickingCategory = true)}>
            {#if cat && categoryId}
              <span class="ddic" style="background:{tint(cat.color)};color:{cat.color}"><Icon name={cat.icon} size={15} /></span>
              <span class="ddv">{CATEGORY_LIST.find((c) => c.id === categoryId)?.label}</span>
            {:else}
              <span class="ddic" style="background:var(--blue-tint);color:var(--blue)"><Icon name="tag" size={15} /></span>
              <span class="ddv ph">Add category</span>
            {/if}
            <span class="ddx"><Icon name="chevD" size={18} /></span>
          </button>
        </div>
      {/if}
      <div>
        <span class="lab">Paid by</span>
        <button type="button" class="dd" onclick={() => (pickingPayer = true)}>
          <Avatar name={payerName} me={payer === me} />
          <span class="ddv">{payer === me ? 'You' : payerName}</span>
          <span class="ddx"><Icon name="chevD" size={18} /></span>
        </button>
      </div>
    </div>

    {#if detailsOnly}
      <!-- Lines are edited on the claim page, not here. -->
    {:else if mode === 'ITEMIZED'}
      <div>
        <span class="lab">Items</span>
        <div class="evcard">
          {#each lines as l, i (i)}
            <div class="item" class:item--rule={i > 0}>
              <div class="item-r1">
                <input class="inp xf-inp item-name" type="text" maxlength="80" placeholder="Item name" aria-label="Item name" bind:value={l.label} />
                <button type="button" class="bin" aria-label={`Remove ${l.label || 'this item'}`} onclick={() => lines.splice(i, 1)}>
                  <Icon name="trash" size={20} />
                </button>
              </div>
              <div class="item-r2">
                <div class="pr pr--start">
                  Qty
                  <div class="stp">
                    <button type="button" aria-label="One fewer" onclick={() => setQty(l, l.qty - 1)}><Icon name="minus" size={18} /></button>
                    <span class="stp-n mono" aria-live="polite">{l.qty}</span>
                    <button type="button" aria-label="One more" onclick={() => setQty(l, l.qty + 1)}><Icon name="plus" size={18} /></button>
                  </div>
                </div>
                <span class="grow"></span>
                <label class="pr">
                  each
                  <span class="pf" class:pf--on={l.driver === 'each'}>
                    <span class="pf-s">{symbol(currency)}</span>
                    <input class="mono" type="text" inputmode="decimal" placeholder="0.00" value={l.each} oninput={(e) => typedEach(l, e.currentTarget.value)} />
                  </span>
                </label>
                <label class="pr pr--strong">
                  total
                  <span class="pf" class:pf--on={l.driver === 'total'}>
                    <span class="pf-s">{symbol(currency)}</span>
                    <input class="mono" type="text" inputmode="decimal" placeholder="0.00" value={l.total} oninput={(e) => typedTotal(l, e.currentTarget.value)} />
                  </span>
                </label>
              </div>
            </div>
          {/each}
          {#if extras}
            <div class="tot tot--sub">
              <span>Plus {extrasLabel}</span>
              <button type="button" class="link" onclick={() => (extras = null)}>Leave off</button>
            </div>
          {/if}
          <div class="tot"><span>Total</span><span class="mono">{money(itemsTotal + extrasTotal, currency)}</span></div>
        </div>
        <button type="button" class="addi" onclick={() => lines.push({ label: '', qty: 1, each: '', total: '', driver: 'total' })}>
          <Icon name="plus" size={18} />Add item
        </button>
      </div>
    {:else if chosen.length > 0}
      <div class="evcard">
        {#each chosen as p (p.key)}
          <div class="prow hair">
            <Avatar name={avatarName(p)} me={p.userId === me} size="sm" />
            {#if mode === 'PERCENT'}
              <span class="grow">
                <span class="pname">{label(p)}</span>
                <span class="psub mono">{money(preview.get(p.key) ?? 0, currency)}</span>
              </span>
              <span class="pin">
                <input
                  class="mono"
                  type="text"
                  inputmode="numeric"
                  aria-label={`${label(p)}'s percentage`}
                  value={p.percent}
                  oninput={(e) => {
                    p.percent = cleanPercent(e.currentTarget.value);
                    e.currentTarget.value = p.percent;
                  }}
                /><span class="pin-s">%</span>
              </span>
            {:else if mode === 'EXACT'}
              <span class="grow pname">{label(p)}</span>
              <span class="pin pin--money">
                <span class="pin-s">{symbol(currency)}</span>
                <input class="mono" type="text" inputmode="decimal" placeholder="0.00" aria-label={`${label(p)}'s amount`} bind:value={p.exact} />
              </span>
            {:else}
              <span class="grow pname">{label(p)}</span>
              <span class="mono pamt">{money(preview.get(p.key) ?? 0, currency)}</span>
            {/if}
          </div>
        {/each}
        {#if mode === 'PERCENT'}
          <div class="math" class:math--ok={percentSum === 100}>
            {#if percentSum === 100}
              <span>Adds up to 100%</span><Icon name="check" size={16} />
            {:else}
              <span>{percentSum < 100 ? `${100 - percentSum}% left to assign` : `${percentSum - 100}% over`}</span>
            {/if}
          </div>
        {:else if mode === 'EXACT' && totalSubunits}
          <div class="math" class:math--ok={exactTotal === totalSubunits}>
            {#if exactTotal === totalSubunits}
              <span>Adds up to {money(totalSubunits, currency)}</span><Icon name="check" size={16} />
            {:else}
              <span>
                {exactTotal < totalSubunits
                  ? `${money(totalSubunits - exactTotal, currency)} left to assign`
                  : `${money(exactTotal - totalSubunits, currency)} over`}
              </span>
            {/if}
          </div>
        {/if}
      </div>
    {:else}
      <p class="sub">Add at least one participant.</p>
    {/if}

    {#if problem}<div class="note note--amber" role="alert">{problem}</div>{/if}
    {#if saveProblem}<div class="note note--amber" role="alert">{saveProblem}</div>{/if}
    {#if canReload}
      <button type="button" class="link" onclick={useLatest}>Discard my draft and load the latest expense</button>
    {/if}
    <button type="button" class="btn xf-save" aria-busy={saving} onclick={save}>{saveLabel}</button>
  </div>
</Screen>

{#if held?.edit.payerUserId}
  <PaymentsInTheWaySheet payments={held.payments} newPayer={held.edit.payerUserId} {me} nameOf={(id) => store.names.get(id) ?? store.name(id)} onconfirm={removeAndSave} onclose={() => (held = null)} />
{/if}

{#if askingFor}
  <Sheet title="Read receipts with AI?" onclose={() => (askingFor = null)}>
    <p class="ai-p">To fill in the bill for you, Evenly sends your receipts to Claude AI.</p>
    <p class="ai-fact"><Icon name="lock" size={20} />It isn't used to train AI</p>
    <button type="button" class="btn btn--ghost" onclick={allowAi}>Allow</button>
    <button type="button" class="btn btn--ghost" onclick={() => (askingFor = null)}>Type it in myself</button>
    <p class="ai-foot">You can turn this off anytime on this page.<br /><a href="/privacy" target="_blank" rel="noopener">Privacy policy</a></p>
  </Sheet>
{/if}

{#if pickingPayer}
  <Sheet title="Who paid?" onclose={() => (pickingPayer = false)}>
    <div class="evcard">
      {#each payerChoices as m (m.userId)}
        <button
          type="button"
          class="prow hair opt"
          aria-pressed={payer === m.userId}
          onclick={() => ((payer = m.userId), (pickingPayer = false))}
        >
          <Avatar name={m.name} me={m.userId === me} size="sm" />
          <span class="grow pname">{m.userId === me ? `You (${m.name})` : m.name}</span>
          {#if payer === m.userId}<span style="color:var(--blue)"><Icon name="check" size={20} /></span>{/if}
        </button>
      {/each}
    </div>
  </Sheet>
{/if}

{#if pickingCategory}
  <Sheet title="Category" onclose={() => (pickingCategory = false)}>
    <div class="evcard">
      {#each CATEGORY_LIST as c (c.id)}
        {@const look = category(c.id)}
        <button
          type="button"
          class="prow hair opt"
          aria-pressed={categoryId === c.id}
          onclick={() => ((categoryId = c.id), (pickingCategory = false))}
        >
          <span class="ddic" style="background:{tint(look.color)};color:{look.color}"><Icon name={look.icon} size={16} /></span>
          <span class="grow pname">{c.label}</span>
          {#if categoryId === c.id}<span style="color:var(--blue)"><Icon name="check" size={20} /></span>{/if}
        </button>
      {/each}
    </div>
  </Sheet>
{/if}

<style>
  /* Sizes follow the app as it draws on an iPhone (design/web-app-parity-v2-mockup.html, screens 4 to 6). */
  .xf {
    display: flex;
    flex-direction: column;
    gap: 18px;
  }
  .xf-file {
    display: none;
  }
  .tb-save {
    height: 40px;
    padding: 0 16px;
    border: none;
    border-radius: 12px;
    background: var(--blue);
    color: #fff;
    font: 600 18px var(--font);
    cursor: pointer;
  }
  .tb-save:active {
    background: var(--blue-press);
  }
  .lab {
    display: block;
    margin-bottom: 8px;
    font-size: 17px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .xf-inp {
    height: 52px;
    font-size: 18px;
    border-radius: 14px;
  }

  /* AddExpenseReceiptCard */
  .scan {
    border: 2px solid var(--blue);
    border-radius: 18px;
    padding: 14px;
  }
  .scan-top {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .scan-ic {
    flex: none;
    width: 42px;
    height: 42px;
    border-radius: 12px;
    background: var(--blue);
    color: #fff;
    display: grid;
    place-items: center;
  }
  .scan-t {
    display: block;
    font-size: 20px;
    font-weight: 700;
  }
  .spark {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    margin-top: 4px;
    padding: 3px 10px;
    border-radius: 99px;
    background: var(--blue-tint);
    color: var(--blue);
    font-size: 15px;
    font-weight: 600;
  }
  .srcs {
    display: flex;
    gap: 8px;
    margin-top: 12px;
  }
  .srcs button {
    flex: 1;
    min-height: 64px;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 4px;
    border: 1px solid var(--border);
    border-radius: 12px;
    background: var(--surface);
    color: var(--ink-2);
    font: 600 16px var(--font);
    cursor: pointer;
  }
  .srcs button :global(svg) {
    color: var(--blue);
  }
  .srcs button:active {
    background: var(--blue-tint);
  }

  /* TitleWithDateRow */
  .td {
    display: flex;
    gap: 10px;
    align-items: flex-start;
  }
  .datebox {
    position: relative;
    flex: none;
  }
  .today {
    height: 40px;
    margin-top: 6px;
    padding: 0 20px;
    border: none;
    border-radius: 99px;
    background: var(--blue-tint);
    color: var(--blue);
    font: 600 18px var(--font);
    white-space: nowrap;
    cursor: pointer;
  }
  .xf-date {
    position: absolute;
    left: 0;
    bottom: 0;
    width: 100%;
    height: 40px;
    opacity: 0;
    pointer-events: none;
  }

  /* AmountField */
  .amt {
    display: flex;
    align-items: center;
    gap: 6px;
    height: 56px;
    padding: 0 8px 0 14px;
    border: 1px solid var(--border-strong);
    border-radius: 14px;
  }
  .amt:focus-within {
    border-color: var(--blue);
  }
  .amt-sym {
    color: var(--ink-2);
    font-size: 20px;
  }
  .amt-in {
    flex: 1;
    min-width: 0;
    border: none;
    outline: none;
    background: none;
    font-size: 26px;
    font-weight: 600;
    color: var(--ink);
  }
  .amt-in::placeholder {
    color: var(--ink-3);
  }
  .cur {
    flex: none;
    display: flex;
    align-items: center;
    gap: 6px;
    padding: 6px 10px;
    border: 1px solid var(--border);
    border-radius: 10px;
    color: var(--ink-2);
    font-size: 17px;
    font-weight: 600;
  }

  /* SplitModeTiles */
  .tiles {
    display: flex;
    gap: 8px;
  }
  .tiles button {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 6px;
    padding: 13px 2px 11px;
    border: 1.5px solid var(--border);
    border-radius: 14px;
    background: var(--page);
    color: var(--ink-2);
    font: 600 17px var(--font);
    cursor: pointer;
  }
  .tiles button.on {
    border: 2px solid var(--blue);
    padding: 12.5px 1.5px 10.5px;
    background: var(--blue-tint);
    color: var(--blue);
  }

  /* People chips */
  .pc {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .pp {
    height: 40px;
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 0 13px 0 6px;
    border: 1px solid var(--border-strong);
    border-radius: 99px;
    background: var(--surface);
    color: var(--ink);
    font: 600 18px var(--font);
    cursor: pointer;
  }
  .pp.on {
    background: var(--blue);
    border-color: var(--blue);
    color: #fff;
  }
  .pp.on :global(.av) {
    background: #fff;
    border-color: #fff;
    color: var(--blue);
  }
  .pp--add {
    padding: 0 14px;
  }
  .xf-new {
    display: flex;
    gap: 8px;
    margin-top: 10px;
    align-items: center;
  }
  .xf-newbtn {
    flex: none;
    width: auto;
    min-height: 48px;
    padding: 0 18px;
  }

  /* Category + Paid by */
  .xf-hint {
    margin: -6px 0 0;
    font-size: 17px;
    color: var(--ink-2);
  }
  .two {
    display: flex;
    gap: 10px;
  }
  .two > div {
    flex: 1;
    min-width: 0;
  }
  .dd {
    width: 100%;
    height: 52px;
    display: flex;
    align-items: center;
    gap: 7px;
    padding: 0 8px 0 10px;
    border: 1px solid var(--border-strong);
    border-radius: 14px;
    background: var(--page);
    color: var(--ink);
    font: 500 17px var(--font);
    text-align: left;
    cursor: pointer;
  }
  .ddic {
    flex: none;
    width: 26px;
    height: 26px;
    border-radius: 50%;
    display: grid;
    place-items: center;
  }
  .ddv {
    min-width: 0;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .ddv.ph {
    color: var(--ink-2);
  }
  .ddx {
    margin-left: auto;
    color: var(--ink-3);
    display: flex;
  }

  /* Per-person card */
  .prow {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 16px;
    width: 100%;
    background: none;
    border-left: none;
    border-right: none;
    border-bottom: none;
    font: inherit;
    color: inherit;
    text-align: left;
  }
  .prow:first-child {
    border-top: none;
  }
  .opt {
    cursor: pointer;
    min-height: 56px;
  }
  .pname {
    display: block;
    font-size: 18px;
    font-weight: 500;
  }
  .psub {
    display: block;
    font-size: 15px;
    color: var(--ink-2);
  }
  .pamt {
    font-size: 18px;
    font-weight: 600;
  }
  .pin {
    flex: none;
    display: flex;
    align-items: center;
    gap: 2px;
    width: 76px;
    height: 44px;
    padding: 0 10px;
    border: 1px solid var(--border-strong);
    border-radius: 10px;
  }
  .pin--money {
    width: 112px;
  }
  .pin:focus-within {
    border-color: var(--blue);
  }
  .pin input {
    width: 100%;
    min-width: 0;
    border: none;
    outline: none;
    background: none;
    font-size: 18px;
    text-align: right;
  }
  .pin-s {
    color: var(--ink-2);
  }
  .math {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 10px 16px;
    border-top: 1px solid var(--border);
    font-size: 16px;
    font-weight: 600;
    color: var(--ink-2);
  }
  .math--ok {
    color: var(--green);
  }

  /* Item card (bill/ItemizedExpenseBody.kt) */
  .item {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 12px;
  }
  .item--rule {
    border-top: 1px solid var(--border);
  }
  .item-r1 {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .item-name {
    flex: 1;
    min-width: 0;
    height: 46px;
  }
  .bin {
    flex: none;
    width: 44px;
    height: 44px;
    display: grid;
    place-items: center;
    border: none;
    border-radius: 22px;
    background: none;
    color: var(--ink-2);
    cursor: pointer;
  }
  .item-r2 {
    display: flex;
    align-items: flex-end;
    gap: 8px;
  }
  .pr {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 3px;
    font-size: 15px;
    color: var(--ink-2);
  }
  .pr--start {
    align-items: flex-start;
  }
  .pr--strong {
    color: var(--ink);
    font-weight: 600;
  }
  .stp {
    display: flex;
    align-items: center;
    gap: 4px;
  }
  .stp button {
    width: 40px;
    height: 40px;
    display: grid;
    place-items: center;
    border: 1px solid var(--border-strong);
    border-radius: 10px;
    background: var(--page);
    color: var(--blue);
    cursor: pointer;
  }
  .stp-n {
    min-width: 24px;
    text-align: center;
    font-size: 18px;
    font-weight: 600;
    color: var(--ink);
  }
  .pf {
    display: flex;
    align-items: center;
    gap: 2px;
    width: 84px;
    height: 40px;
    padding: 0 8px;
    border: 1px solid var(--border-strong);
    border-radius: 10px;
  }
  .pf--on {
    border: 2px solid var(--blue);
    padding: 0 7px;
    background: var(--blue-tint);
  }
  .pf-s {
    color: var(--ink-2);
    font-size: 16px;
  }
  .pf input {
    width: 100%;
    min-width: 0;
    border: none;
    outline: none;
    background: none;
    font-size: 17px;
    color: var(--ink);
    text-align: right;
  }
  .tot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 12px 16px;
    border-top: 1px solid var(--border);
    font-size: 18px;
    font-weight: 600;
  }
  .tot--sub {
    font-size: 16px;
    font-weight: 500;
    color: var(--ink-2);
  }
  .addi {
    display: flex;
    align-items: center;
    gap: 6px;
    min-height: 44px;
    margin-top: 6px;
    padding: 0 4px;
    border: none;
    background: none;
    color: var(--blue);
    font: 600 18px var(--font);
    cursor: pointer;
  }
  .xf-save {
    margin-top: 4px;
  }
  .ai-on { margin: -6px 2px 0; font-size: 13.5px; color: var(--ink-2); }
  .ai-on button { padding: 8px 4px; border: 0; background: none; font: inherit; font-weight: 600; color: var(--blue); cursor: pointer; }
  .ai-p { margin: 0 0 14px; line-height: 1.45; color: var(--ink-2); }
  .ai-fact { display: flex; align-items: center; gap: 10px; margin: 0 0 18px; font-weight: 600; }
  .ai-foot { margin: 14px 0 0; text-align: center; font-size: 13.5px; line-height: 1.7; color: var(--ink-2); }
  .ai-foot a { font-weight: 600; color: var(--blue); }
</style>
