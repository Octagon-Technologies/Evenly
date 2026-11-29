/**
 * `/b/:token` is the whole route table (spec §3.1). Static SPA: the host rewrites every path to
 * `index.html` (see `public/_redirects`) and the token is read back off the pathname here.
 *
 * The token is a 128-bit base62 value, so it is matched by shape rather than trusted — a malformed
 * path gets the "no token" screen instead of a request that could only ever fail.
 */

import { articleBySlug } from './help.ts';

/**
 * `/j/:token` is the group invite link (a UUID-shaped token), not a bill. Matched by shape like the bill one.
 *
 * Anything after the token is ignored rather than rejected: some share targets fold the whole share
 * message into the URL (`/j/<token>%0ASee%20what%20you%20owe…`), and an exact match sent those guests
 * to the waitlist instead of their group.
 */
const JOIN_PATH = /^\/j\/([0-9A-Za-z-]{16,64})(?=$|\/|%|\s)/;

// `/s/` is a quick split's link: the same bill token, on the one path the app claims as an app link
// (docs/features/one-time-splits.md, A3). On the web the two are identical.
const BILL_PATH = /^\/[bs]\/([0-9A-Za-z]{16,64})(?=$|\/|%|\s)/;

export function billTokenFromLocation(loc: { pathname: string; search: string } = window.location): string | null {
  const match = BILL_PATH.exec(loc.pathname);
  if (match) return match[1];
  // Dev and QR-less testing: `?b=<token>` works anywhere, including the Vite dev server root.
  const query = new URLSearchParams(loc.search).get('b');
  return query && /^[0-9A-Za-z]{16,64}$/.test(query) ? query : null;
}

/** The link a payer hands out — used by the "share" copy on the summary. */
export function billUrl(token: string): string {
  return `${window.location.origin}/b/${token}`;
}

/**
 * The site's whole route table, now that it also carries the marketing pages (home, privacy,
 * terms) alongside the claim flow. A bill token, wherever it's found, always wins — a malformed
 * `/b/:token` still isn't a route this table knows, so it falls through to the landing page rather
 * than a broken claim screen.
 *
 * **Pre-launch, `/` *is* the waitlist.** There is no app to install yet, so a landing page whose
 * job is to send people to a store is a page that sends them nowhere; every visit is worth an
 * email address instead. `/waitlist` renders the same component so existing links keep working, and
 * `seo.ts` canonicalises it to `/` so the two URLs are never indexed as duplicates. The editorial
 * home page is parked at `/home` (kept, unlinked and `noindex`) and comes back to `/` on launch day
 * with `PRE_LAUNCH` in `format.ts`.
 */
export type Route =
  | { kind: 'bill'; token: string }
  | { kind: 'join'; token: string }
  | { kind: 'home' }
  | { kind: 'privacy' }
  | { kind: 'terms' }
  | { kind: 'delete-account' }
  | { kind: 'support' }
  | { kind: 'help' }
  | { kind: 'help-article'; slug: string }
  | { kind: 'waitlist' }
  | { kind: 'admin' };

export function resolveRoute(loc: { pathname: string; search: string } = window.location): Route {
  const token = billTokenFromLocation(loc);
  if (token) return { kind: 'bill', token };
  const join = JOIN_PATH.exec(loc.pathname);
  if (join) return { kind: 'join', token: join[1] };
  const path = loc.pathname.replace(/\/$/, '') || '/';
  if (path === '/privacy') return { kind: 'privacy' };
  if (path === '/terms') return { kind: 'terms' };
  if (path === '/delete-account') return { kind: 'delete-account' };
  if (path === '/support') return { kind: 'support' };
  if (path === '/help') return { kind: 'help' };
  // Only a slug `lib/help.ts` knows is an article; anything else falls through like any unknown path,
  // which is also what the host serves for it (the catch-all rewrite to `/`).
  const help = /^\/help\/([a-z0-9-]+)$/.exec(path);
  if (help && articleBySlug(help[1])) return { kind: 'help-article', slug: help[1] };
  if (path === '/waitlist') return { kind: 'waitlist' };
  if (path === '/home') return { kind: 'home' };
  if (path === '/admin') return { kind: 'admin' };
  return { kind: 'waitlist' };
}
