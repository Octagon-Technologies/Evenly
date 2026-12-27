/**
 * Moves between the site's own pages without reloading the document. A reload throws away everything already on
 * the phone and shows the first-visit loader again, so only a link from outside should cost one.
 */
import { replaceUrl } from './back.ts';

let handler: ((path: string) => void) | null = null;

/** `App.svelte` registers the route table's owner here. */
export function onNavigate(next: (path: string) => void): void {
  handler = next;
}

/** What someone just finished picking, for the group page to open on their balance with the payer. */
export interface FinishedPicks {
  title: string;
  shareSubunits: number;
  currency: string;
  payerUserId: string | null;
}

let finishedPicks: FinishedPicks | null = null;

/** Read once by the group page as it opens, so a later visit starts on Expenses as usual. */
export function takeFinishedPicks(): FinishedPicks | null {
  const picks = finishedPicks;
  finishedPicks = null;
  return picks;
}

/** Opens [path] in place of the current page: Back does not return to it. */
export function openInPlace(path: string, picks: FinishedPicks | null = null): void {
  finishedPicks = picks;
  if (!handler) {
    window.location.replace(path);
    return;
  }
  replaceUrl(path);
  handler(path);
}
