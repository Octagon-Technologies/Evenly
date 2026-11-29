/**
 * Who owes whom in a group: a hand-port of `domain/balance/BilateralBalance.kt`'s
 * `buildDirectedBalances`. Kotlin is the authority; this is what the web group page shows.
 *
 * One debt per direction, within one currency. Nothing nets (spec D-02): if Bob owes Tom $50 and Tom
 * owes Bob $100, both come back, so each figure is exactly what settling that direction asks for. A
 * share's `remaining` arrives already derived by the server the same way the app derives it: owed minus
 * live payments, 0 for the payer.
 */

/** One person's outstanding part of one expense, from the payer's side. */
export interface OpenShare {
  payerUserId: string;
  participantUserId: string;
  currency: string;
  remainingSubunits: number;
}

/** [debtorUserId] owes [creditorUserId] this much, in this currency. Always strictly positive. */
export interface Debt {
  debtorUserId: string;
  creditorUserId: string;
  currency: string;
  amountSubunits: number;
}

export function buildDirectedBalances(shares: readonly OpenShare[]): Debt[] {
  const key = (c: string, payer: string, participant: string) => `${c}\u0000${payer}\u0000${participant}`;
  const owed = new Map<string, number>();
  for (const s of shares) {
    if (s.remainingSubunits <= 0) continue;
    if (s.payerUserId === s.participantUserId) continue;
    const k = key(s.currency, s.payerUserId, s.participantUserId);
    owed.set(k, (owed.get(k) ?? 0) + s.remainingSubunits);
  }
  const debts: Debt[] = [];
  for (const [k, amountSubunits] of owed) {
    const [currency, payer, participant] = k.split('\u0000');
    debts.push({ debtorUserId: participant, creditorUserId: payer, currency, amountSubunits });
  }
  return debts;
}

/** The debts that involve [me]: what I owe each person, and what each person owes me. */
export function myDebts(debts: readonly Debt[], me: string): { iOwe: Debt[]; owedToMe: Debt[] } {
  return {
    iOwe: debts.filter((d) => d.debtorUserId === me),
    owedToMe: debts.filter((d) => d.creditorUserId === me),
  };
}
