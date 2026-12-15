/** Keep the help answer and both file pickers in sync with group-visible proof delivery. */
export const PROOF_AUDIENCE = 'Everyone in this group can see it, including people who join later. Anyone with the image link can open it. Hide bank details before sharing.';

export function chooseProof(pick: () => void, confirm: (message: string) => boolean = (message) => window.confirm(message)): void {
  if (confirm('Share a screenshot?\n\n' + PROOF_AUDIENCE)) pick();
}
