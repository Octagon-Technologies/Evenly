import type { BillResponse, ExpenseState, GroupEdit } from './api.ts';
import { CATEGORY_LIST } from './category.ts';
import { capitalizeName, money, shortDate } from './format.ts';

export interface BillChangeRow {
  key: string;
  editId: string;
  actor: string;
  sentence: string;
  at: number;
  targets: string[];
  requestId?: string | null;
  state: 'live' | 'undone' | 'changed' | 'app';
  note?: string;
  canUndo: boolean;
}

export function mergeBillChanges(bill: BillResponse | null, groupEdits: GroupEdit[] = [], names: Record<string, string> = {}, currency = 'USD', itemized = true): BillChangeRow[] {
  const name = (id: string | null | undefined) => capitalizeName(id && (bill?.namesByUser[id] ?? names[id]) || 'Someone');
  const rows: BillChangeRow[] = [];
  for (const e of bill?.pendingEdits ?? []) {
    const label = e.proposed_label ?? e.previous_label ?? 'an item';
    const oldLabel = e.previous_label ?? label;
    const price = (total: number | null | undefined, unit: number | null, qty: number | null) => money(total ?? (unit ?? 0) * (qty ?? 1), currency);
    let sentence = '';
    switch (e.kind) {
      case 'ADD': sentence = 'added ' + label + ((e.proposed_quantity ?? 1) > 1 ? ' × ' + e.proposed_quantity : ''); break;
      case 'REMOVE': sentence = 'removed ' + oldLabel; break;
      case 'RELABEL': sentence = 'renamed ' + oldLabel + ' to ' + label; break;
      case 'REQUANTITY': sentence = 'changed ' + label + ' from ' + e.previous_quantity + ' to ' + e.proposed_quantity; break;
      case 'REPRICE':
        sentence = 'changed the price of ' + label;
        if (e.proposed_line_total_subunits != null && e.previous_line_total_subunits != null)
          sentence += ' from ' + money(e.previous_line_total_subunits, currency) + ' to ' + money(e.proposed_line_total_subunits, currency);
        else if (e.previous_line_total_subunits == null && e.previous_unit_price_subunits != null && e.proposed_unit_price_subunits != null)
          sentence += ' from ' + price(null, e.previous_unit_price_subunits, 1) + ' to ' + price(null, e.proposed_unit_price_subunits, 1) + ' each';
        break;
    }
    const state = e.decision === 'UNDONE' ? 'undone' : e.changedSince || e.canUndo === false ? 'changed' : 'live';
    rows.push({
      key: 'line:' + e.id, editId: e.id, actor: name(e.proposed_by), sentence, at: e.proposed_at,
      targets: e.item_id ? ['line:' + e.item_id] : [], requestId: e.request_id, state, canUndo: e.decision === 'APPLIED' && state === 'live',
      note: state === 'undone' ? 'Undone by ' + name(e.decided_by) : state === 'changed' ? 'Changed again since' : undefined,
    });
  }
  const edits = bill?.webExpenseEdits ?? groupEdits;
  for (const e of edits) {
    const descriptions: [keyof ExpenseState, string][] = [];
    const b = e.before, a = e.after;
    if (b.title !== a.title) descriptions.push(['title', 'renamed ' + b.title + ' to ' + a.title]);
    if (a.date !== undefined && b.date !== a.date) descriptions.push(['date', 'moved it to ' + shortDate(a.date)]);
    if (a.category !== undefined && b.category !== a.category) descriptions.push(['category', 'filed it under ' + (CATEGORY_LIST.find(c => c.id === a.category)?.label ?? 'Other')]);
    if (b.payer !== a.payer) descriptions.push(['payer', 'set ' + name(a.payer) + ' as the payer']);
    for (const [key, label] of [['tax', 'tax'], ['gratuity', 'gratuity'], ['other', 'other charges'], ['tip', 'tip'], ['discount', 'discount']] as const) {
      if (a[key] !== undefined && b[key] !== a[key]) descriptions.push([key, 'changed the ' + label + ' from ' + money(b[key] ?? 0, currency) + ' to ' + money(a[key]!, currency)]);
    }
    if (!itemized) {
      if (b.amount !== a.amount) descriptions.push(['amount', 'changed the total from ' + money(b.amount, currency) + ' to ' + money(a.amount, currency)]);
      if (b.split_mode !== a.split_mode || JSON.stringify(b.shares) !== JSON.stringify(a.shares)) descriptions.push(['shares', 'changed the split']);
    }
    const state = e.undone ? 'undone' : e.changedSince || e.canUndo === false ? 'changed' : 'live';
    // Legacy multi-field edits have a single Undo id. If any field was touched, the entire undo is unsafe.
    for (const [field, sentence] of descriptions) rows.push({
      key: 'field:' + e.id + ':' + field, editId: e.id, actor: name(e.actorUserId), sentence, at: e.createdAt,
      targets: descriptions.map(([f]) => 'field:' + f), requestId: e.requestId, state, canUndo: state === 'live',
      note: state === 'undone' ? 'Undone by ' + name(e.undoneByUserId) : state === 'changed' ? 'Changed again since' : undefined,
    });
  }
  for (const e of bill?.expenseHistory ?? []) {
    if (e.kind !== 'EDITED') continue;
    // The server supplies only app edits, excluding the mirrors of web writes.
    rows.push({ key: 'app:' + e.id, editId: e.id, actor: name(e.actorUserId), sentence: 'edited this bill in the app', at: e.createdAt,
      targets: [...(e.fields ?? []).map(f => 'field:' + f), ...(e.itemIds ?? []).map(id => 'line:' + id)], state: 'app', note: 'In the app', canUndo: false });
  }
  rows.sort((a, b) => b.at - a.at || (a.requestId ?? a.editId).localeCompare(b.requestId ?? b.editId));
  for (let i = 0; i < rows.length; i++) {
    const row = rows[i];
    if (row.state !== 'live') continue;
    if (rows.slice(0, i).some(later => later.at > row.at && later.editId !== row.editId && (!row.requestId || row.requestId !== later.requestId) && later.targets.some(t => row.targets.includes(t)))) {
      row.state = 'changed';
      row.canUndo = false;
      row.note = 'Changed again since';
    }
  }
  return rows;
}
