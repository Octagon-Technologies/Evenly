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

/** Opens [path] in place of the current page: Back does not return to it. */
export function openInPlace(path: string): void {
  if (!handler) {
    window.location.replace(path);
    return;
  }
  replaceUrl(path);
  handler(path);
}
