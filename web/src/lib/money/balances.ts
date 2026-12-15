/**
 * Who owes whom in a group: a hand-port of `domain/balance/BilateralBalance.kt`. Kotlin is the authority.
 *
 * `buildDirectedBalances` is the ledger's view, one debt per direction. Anything a person reads goes through
 * `netByPair` first (D-02): if Bob owes Tom $50 and Tom owes Bob $100, the page says Tom owes Bob $50 and
 * settling asks for that same $50. Triangles are never simplified and currencies never mix. A share's
 * `remaining` arrives already derived by the server the same way the app derives it: owed minus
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

/** One pair's difference. [cancelledSubunits] is the smaller side, which the larger one absorbs. */
export interface NetDebt extends Debt {
  cancelledSubunits: number;
}

/** One row per pair and currency. An even pair keeps its row at 0, since its bills are still open. */
export function netByPair(debts: readonly Debt[]): NetDebt[] {
  const pairs = new Map<string, NetDebt>();
  for (const d of debts) {
    const key = JSON.stringify([d.currency, ...[d.debtorUserId, d.creditorUserId].sort()]);
    const held = pairs.get(key);
    if (!held) {
      pairs.set(key, { ...d, cancelledSubunits: 0 });
      continue;
    }
    // `buildDirectedBalances` gives each direction once, so a second row is always the other direction.
    const bigger = held.amountSubunits >= d.amountSubunits ? held : d;
    const smaller = bigger === held ? d : held;
    pairs.set(key, {
      ...bigger,
      amountSubunits: bigger.amountSubunits - smaller.amountSubunits,
      cancelledSubunits: smaller.amountSubunits,
    });
  }
  return [...pairs.values()];
}

/** The net debts that involve [me]: who I owe, who owes me, and who I am even with. */
export function myDebts(
  debts: readonly NetDebt[], me: string,
): { iOwe: NetDebt[]; owedToMe: NetDebt[]; even: NetDebt[] } {
  const mine = debts.filter((d) => d.debtorUserId === me || d.creditorUserId === me);
  return {
    iOwe: mine.filter((d) => d.amountSubunits > 0 && d.debtorUserId === me),
    owedToMe: mine.filter((d) => d.amountSubunits > 0 && d.creditorUserId === me),
    even: mine.filter((d) => d.amountSubunits === 0),
  };
}
