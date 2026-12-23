import type { BillChargeFields, BillDetailsFields, BillEditCurrent, BillEditRequest, BillLineEdit, BillLineFields, BillResponse, FieldEdits } from './api.ts';
import { amount, parseAmount } from './format.ts';

export const DETAIL_FIELDS = ['title', 'date', 'categoryId', 'payerId'] as const;
export const CHARGE_FIELDS = ['tax', 'gratuity', 'other', 'tip', 'discount'] as const;
const LINE_FIELDS = ['label', 'quantity', 'lineTotalSubunits'] as const;
export const FIELD_LABELS: Record<string, string> = {
  title: 'Title', date: 'Date', categoryId: 'Category', payerId: 'Paid by',
  tax: 'Tax', gratuity: 'Gratuity', other: 'Other charges', tip: 'Tip', discount: 'Discount',
  label: 'Item name', quantity: 'Quantity', lineTotalSubunits: 'Total', remove: 'Remove item',
};

export function billSnapshot(bill: BillResponse): BillEditCurrent {
  return {
    splitVersion: bill.expense.splitVersion,
    details: {
      title: bill.expense.title, date: bill.expense.date ?? '', categoryId: bill.expense.categoryId ?? null,
      payerId: bill.payer.userId,
    },
    charges: {
      tax: bill.expense.taxSubunits ?? 0, gratuity: bill.expense.gratuitySubunits ?? 0,
      other: bill.expense.otherChargesSubunits ?? 0, tip: bill.expense.tipSubunits ?? 0,
      discount: bill.expense.discountSubunits ?? 0,
    },
    lines: bill.items.map(i => ({ itemId: i.id, label: i.label, quantity: i.quantity, lineTotalSubunits: i.line_total_subunits })),
  };
}

export interface DraftLine {
  key: string;
  itemId?: string;
  label: string;
  quantity: number;
  each: string;
  total: string;
  driver: 'each' | 'total';
  removed: boolean;
}

export function draftLine(line: BillLineFields & { itemId: string }, currency: string): DraftLine {
  return {
    key: line.itemId, itemId: line.itemId, label: line.label, quantity: line.quantity,
    each: amount(Math.round(line.lineTotalSubunits / line.quantity), currency),
    total: amount(line.lineTotalSubunits, currency), driver: 'total', removed: false,
  };
}

export function lineTotal(line: DraftLine, currency: string): number | null {
  const price = parseAmount(line.driver === 'each' ? line.each : line.total, currency);
  if (price === null || price < 0) return null;
  const total = line.driver === 'each' ? price * line.quantity : price;
  return Number.isSafeInteger(total) ? total : null;
}
export function priceChanged(line: DraftLine, driver: 'each' | 'total', raw: string, currency: string) {
  line.driver = driver;
  line[driver] = raw;
  updatePrice(line, currency);
}
function updatePrice(line: DraftLine, currency: string) {
  const total = lineTotal(line, currency);
  if (line.driver === 'each') line.total = total === null ? '' : amount(total, currency);
  else line.each = total === null ? '' : amount(Math.round(total / line.quantity), currency);
}
export function quantityChange(line: DraftLine, delta: number, currency: string): 'remove' | 'updated' {
  if (line.quantity + delta < 1) return 'remove';
  line.quantity += delta;
  updatePrice(line, currency);
  return 'updated';
}
export function appendOrReuseLine(lines: DraftLine[], newKey: () => string): string {
  const last = lines.at(-1);
  if (last && !last.itemId && !last.removed && !last.label.trim() && !last.each && !last.total) return last.key;
  const key = newKey();
  lines.push({ key, label: '', quantity: 1, each: '', total: '', driver: 'each', removed: false });
  return key;
}
/** Keep focus synchronous when possible (iOS only opens the keyboard in a user gesture). */
export function focusAddedLine(input: HTMLInputElement, row: HTMLElement, addButton: HTMLElement) {
  input.focus({ preventScroll: true });
  // The Add button is just below the new row. Align it to the visible bottom, including the row.
  const reveal = () => {
    addButton.scrollIntoView({ block: 'end', behavior: 'instant' });
    const viewport = window.visualViewport;
    if (viewport && row.getBoundingClientRect().bottom > viewport.offsetTop + viewport.height) {
      row.scrollIntoView({ block: 'start', behavior: 'instant' });
    }
  };
  reveal();
  requestAnimationFrame(reveal);
  window.visualViewport?.addEventListener('resize', reveal, { once: true });
}

function fieldEdits<T extends object>(base: T, draft: T, keys: readonly (keyof T)[]): FieldEdits<T> {
  const edits: FieldEdits<T> = {};
  for (const key of keys) if (base[key] !== draft[key]) edits[key] = { base: base[key], value: draft[key] };
  return edits;
}

export function buildBillEdit(base: BillEditCurrent, details: BillDetailsFields, charges: BillChargeFields, rows: DraftLine[], currency: string): BillEditRequest {
  const lines: BillLineEdit[] = [];
  for (const row of rows) {
    const old = base.lines.find(l => l.itemId === row.itemId);
    if (row.removed) {
      if (old) lines.push({ op: 'remove', itemId: old.itemId, base: { label: old.label, quantity: old.quantity, lineTotalSubunits: old.lineTotalSubunits } });
      continue;
    }
    const total = lineTotal(row, currency);
    if (total === null) throw new Error('Add what each item cost.');
    const next = { label: row.label.trim(), quantity: row.quantity, lineTotalSubunits: total };
    if (!old) {
      lines.push({ op: 'add', ...next });
      continue;
    }
    const edit: BillLineEdit = { op: 'edit', itemId: old.itemId, base: {} };
    for (const k of LINE_FIELDS) {
      if (old[k] === next[k]) continue;
      Object.assign(edit, { [k]: next[k] });
      Object.assign(edit.base!, { [k]: old[k] });
    }
    if (Object.keys(edit.base!).length) {
      edit.base = { label: old.label, quantity: old.quantity, lineTotalSubunits: old.lineTotalSubunits };
      lines.push(edit);
    }
  }
  return { baseSplitVersion: base.splitVersion, details: fieldEdits(base.details, details, DETAIL_FIELDS), charges: fieldEdits(base.charges, charges, CHARGE_FIELDS), lines };
}

export function hasBillEdits(edit: BillEditRequest): boolean {
  return !!(Object.keys(edit.details ?? {}).length || Object.keys(edit.charges ?? {}).length || edit.lines.length);
}

type Value = string | number | null;
export interface EditConflict {
  key: string;
  label: string;
  mine: Value;
  theirs: Value;
  /** Choose by rebuilding the request against the same snapshot. */
}
export type ConflictChoices = Record<string, 'mine' | 'theirs'>;

/** Rebase individual changed fields, not the whole form. Conflicts remain explicit until chosen. */
export function rebaseBillEdit(edit: BillEditRequest, current: BillEditCurrent, choices: ConflictChoices = {}) {
  const conflicts: EditConflict[] = [];
  const next: BillEditRequest = { baseSplitVersion: current.splitVersion, details: {}, charges: {}, lines: [] };
  function keep(key: string, label: string, base: Value, mine: Value, theirs: Value): boolean {
    if (mine === theirs) return false;
    if (base === theirs) return true;
    if (choices[key]) return choices[key] === 'mine';
    conflicts.push({ key, label, mine, theirs });
    return false;
  }
  function fields<T extends BillDetailsFields | BillChargeFields>(group: string, changes: FieldEdits<T> | undefined, values: T, output: FieldEdits<T>) {
    for (const key of Object.keys(changes ?? {}) as (keyof T)[]) {
      const change = changes![key]!;
      if (keep(group + '.' + String(key), FIELD_LABELS[String(key)], change.base as Value, change.value as Value, values[key] as Value)) {
        output[key] = { base: values[key], value: change.value };
      }
    }
  }
  fields('details', edit.details, current.details, next.details!);
  fields('charges', edit.charges, current.charges, next.charges!);
  for (const line of edit.lines) {
    if (line.op === 'add') { next.lines.push(line); continue; }
    const now = current.lines.find(l => l.itemId === line.itemId);
    const label = now?.label ?? line.base?.label ?? 'Item';
    const key = 'line.' + line.itemId;
    if (line.op === 'remove') {
      if (!now) continue;
      const changed = LINE_FIELDS.some(f => line.base?.[f] !== now[f]);
      if (!changed || keep(key + '.remove', 'Remove ' + label, 'Unchanged', 'Remove', 'Changed')) {
        next.lines.push({ op: 'remove', itemId: line.itemId, base: { label: now.label, quantity: now.quantity, lineTotalSubunits: now.lineTotalSubunits } });
      }
      continue;
    }
    if (!now) {
      // A removed line cannot be edited in place. Keep mine explicitly recreates it unassigned.
      if (keep(key + '.missing', label, 'On bill', 'Add it back', 'Removed')) {
        const restored = { ...line.base, ...line };
        if (restored.label !== undefined && restored.quantity !== undefined && restored.lineTotalSubunits !== undefined)
          next.lines.push({ op: 'add', label: restored.label, quantity: restored.quantity, lineTotalSubunits: restored.lineTotalSubunits });
      }
      continue;
    }
    const rebased: BillLineEdit = { op: 'edit', itemId: line.itemId, base: {} };
    for (const f of LINE_FIELDS) {
      const mine = line[f];
      if (mine !== undefined && keep(key + '.' + f, label + ': ' + FIELD_LABELS[f], line.base?.[f] ?? null, mine, now[f])) {
        Object.assign(rebased, { [f]: mine });
        Object.assign(rebased.base!, { [f]: now[f] });
      }
    }
    if (Object.keys(rebased.base!).length) next.lines.push(rebased);
  }
  return { edit: next, conflicts };
}

export function applyBillDraft(current: BillEditCurrent, edit: BillEditRequest, currency: string, newKey: () => string) {
  const details = { ...current.details };
  const charges = { ...current.charges };
  for (const k of DETAIL_FIELDS) if (edit.details?.[k]) Object.assign(details, { [k]: edit.details[k]!.value });
  for (const k of CHARGE_FIELDS) if (edit.charges?.[k]) charges[k] = edit.charges[k]!.value;
  const rows = current.lines.map(line => draftLine(line, currency));
  for (const line of edit.lines) {
    const row = rows.find(r => r.itemId === line.itemId);
    if (line.op === 'remove' && row) row.removed = true;
    else if (line.op === 'edit' && row) {
      row.label = line.label ?? row.label;
      row.quantity = line.quantity ?? row.quantity;
      row.total = line.lineTotalSubunits === undefined ? row.total : amount(line.lineTotalSubunits, currency);
      row.driver = 'total';
      updatePrice(row, currency);
    } else if (line.op === 'add' && line.label !== undefined && line.quantity !== undefined && line.lineTotalSubunits !== undefined) {
      const draft = draftLine({ itemId: newKey(), label: line.label, quantity: line.quantity, lineTotalSubunits: line.lineTotalSubunits }, currency);
      delete draft.itemId;
      rows.push(draft);
    }
  }
  return { details, charges, rows };
}
