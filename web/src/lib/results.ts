/** The amount and direction must describe the same payment state. */
export function resultHero(payer: boolean, payerName: string, total: number, remaining: number | null) {
  if (payer || remaining === null) return { label: 'Your share', amount: total, paid: false };
  if (remaining === 0) return { label: `You paid ${payerName}`, amount: total, paid: true };
  if (remaining < total) return { label: `You still owe ${payerName}`, amount: remaining, paid: false };
  return { label: `You owe ${payerName}`, amount: remaining, paid: false };
}
