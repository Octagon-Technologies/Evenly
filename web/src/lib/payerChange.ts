/** The payments sheet's words, the app's `PaymentsInTheWayUi` (ui/screen/expense/PaymentsInTheWaySheet.kt). */
import type { BlockingPayment } from './api.ts';

export type NameOf = (userId: string) => string;

export function payerChangeTitle(newPayer: string, me: string | null, nameOf: NameOf): string {
  return `Change who paid to ${newPayer === me ? 'you' : nameOf(newPayer)}?`;
}

export function payerChangeBody(payments: BlockingPayment[], newPayer: string, me: string | null, nameOf: NameOf): string {
  const payers = [...new Set(payments.map((p) => p.fromUserId))];
  const payees = [...new Set(payments.map((p) => p.toUserId))];
  const mid = (id: string) => (id === me ? 'you' : nameOf(id));
  const who = payers.length > 1 ? `${payers.length} people` : payers[0] === me ? 'You' : nameOf(payers[0]);
  const paid = payees.length === 1 ? `${who} already paid ${mid(payees[0])} for this.` : `${who} already made payments for this.`;
  const which = payments.length === 1 ? 'that payment' : payers.length === 1 ? 'those payments' : 'their payments';
  // The new payer won't owe on this bill, so the sentence can't say everyone will.
  if (payers.includes(newPayer)) return `${paid} Remove ${which} to change who paid.`;
  const owes = payers.length > 1 ? "they'll owe" : payers[0] === me ? "you'll owe" : `${nameOf(payers[0])} will owe`;
  return `${paid} Remove ${which}, and ${owes} ${mid(newPayer)} instead.`;
}

export function removeLabel(count: number): string {
  return count === 1 ? 'Remove payment and save' : `Remove ${count} payments and save`;
}

export function alsoPaidFor(titles: string[]): string | null {
  if (titles.length === 0) return null;
  const names = titles.length === 1 ? titles[0]
    : titles.length === 2 ? `${titles[0]} and ${titles[1]}`
      : `${titles[0]}, ${titles[1]} and ${titles.length - 2} more`;
  return `Also paid for ${names}. ${titles.length === 1 ? 'That' : 'Those'} will be unpaid again.`;
}
