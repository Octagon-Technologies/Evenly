/**
 * Identity is group-scoped and durable; bill authorisation stays live until revoked (spec §2.2).
 *
 * This file owns the durable half: a browser token that says "I am Purity in this group", kept so a
 * guest recognised at Ramen night is still recognised at Sunday roast, independently of either bill
 * link. It stores nothing about the bill itself.
 *
 * `localStorage`, not a cookie: the token is sent explicitly in the request body, so there is no
 * ambient credential for a cross-site request to ride on.
 *
 * **The chicken-and-egg**, and why there are two keys. The server scopes a session to a group; the
 * browser only learns which group a link belongs to *after* `resolve` answers, and `resolve` wants
 * the session token in the same breath. So a token is filed twice:
 *
 * - under its **bill token** — the fast path, and the common one: same link, later that evening;
 * - under its **group name** — the §2.2 path: a different bill, same group, weeks later.
 *
 * A group name is not globally unique, so the group key can produce a token from a different group.
 * That is harmless by construction: the server resolves sessions within the link's own group and
 * simply finds nothing, and the guest lands on the evidence list — the same place an unknown visitor
 * lands. Erring toward asking is the correct side of §2.3 to be wrong on.
 */

const PREFIX = 'evenly.web.session.';

function safeStorage(): Storage | null {
  try {
    // Private-mode Safari and a locked-down browser both throw here rather than returning null.
    const s = window.localStorage;
    const probe = `${PREFIX}probe`;
    s.setItem(probe, '1');
    s.removeItem(probe);
    return s;
  } catch {
    return null;
  }
}

function billKey(billToken: string): string {
  return `${PREFIX}b.${billToken}`;
}

function groupKey(groupName: string): string {
  return `${PREFIX}g.${groupName.trim().toLowerCase()}`;
}

/**
 * With no storage the guest is simply never recognised — she picks her name again, which is the E6
 * path ("cleared storage mid-bill") and already works. Nothing here throws.
 */
export function tokenForBill(billToken: string): string | null {
  return safeStorage()?.getItem(billKey(billToken)) ?? null;
}

export function tokenForGroup(groupName: string): string | null {
  return safeStorage()?.getItem(groupKey(groupName)) ?? null;
}

export function saveSessionToken(billToken: string, groupName: string, sessionToken: string): void {
  const s = safeStorage();
  if (!s) return;
  s.setItem(billKey(billToken), sessionToken);
  s.setItem(groupKey(groupName), sessionToken);
}

/**
 * "Not Purity? Use a different name" (E4) and "someone else's turn with the phone" (E5). Drops both
 * filings, so the next resolve treats this browser as an unknown visitor.
 */
export function clearSessionToken(billToken: string, groupName: string): void {
  const s = safeStorage();
  if (!s) return;
  s.removeItem(billKey(billToken));
  s.removeItem(groupKey(groupName));
}

function inviteKey(inviteToken: string): string {
  return `${PREFIX}i.${inviteToken}`;
}

/** A session made on the group invite page (`/j/`). Read before the group's name is known, like a bill's. */
export function tokenForInvite(inviteToken: string): string | null {
  return safeStorage()?.getItem(inviteKey(inviteToken)) ?? null;
}

/**
 * Filed under the invite and under the group name, so a guest who joins from the invite page is
 * recognised later on any bill link in that group (the §2.2 path above).
 */
export function saveInviteSession(inviteToken: string, groupName: string, sessionToken: string): void {
  const s = safeStorage();
  if (!s) return;
  s.setItem(inviteKey(inviteToken), sessionToken);
  s.setItem(groupKey(groupName), sessionToken);
}

export function clearInviteSession(inviteToken: string, groupName: string): void {
  const s = safeStorage();
  if (!s) return;
  s.removeItem(inviteKey(inviteToken));
  s.removeItem(groupKey(groupName));
}

/** A link this browser holds a session on: what the web home page lists (`screens/home/WebHome.svelte`). */
export interface JoinedLink {
  token: string;
  kind: 'invite' | 'bill';
  sessionToken: string;
}

/**
 * Every invite and bill link this browser has a session on, read straight off the keys above, so a guest who
 * joined before the home page existed still finds their groups on it. Group-name filings are skipped: they
 * hold no link to open.
 */
export function joinedLinks(): JoinedLink[] {
  const s = safeStorage();
  if (!s) return [];
  const out: JoinedLink[] = [];
  for (let i = 0; i < s.length; i++) {
    const key = s.key(i);
    if (!key?.startsWith(PREFIX)) continue;
    const rest = key.slice(PREFIX.length);
    const kind = rest.startsWith('i.') ? 'invite' : rest.startsWith('b.') ? 'bill' : null;
    const sessionToken = s.getItem(key);
    if (kind && sessionToken) out.push({ token: rest.slice(2), kind, sessionToken });
  }
  return out;
}

/** Drops one link from this browser, for a home row whose group or bill no longer exists. */
export function forgetLink(link: Pick<JoinedLink, 'token' | 'kind'>): void {
  const s = safeStorage();
  s?.removeItem(link.kind === 'invite' ? inviteKey(link.token) : billKey(link.token));
  s?.removeItem(`${SEEN_PREFIX}${link.token}`);
}

const SEEN_PREFIX = 'evenly.web.seen.';

/** What this browser last saw of a link: the group's change version (for the home page's unread dot) and
 *  its name and emoji, so a row whose group was since deleted can still say which group it was. */
export interface SeenLink {
  version: number | null;
  name: string;
  emoji: string;
}

export function seenLink(token: string): SeenLink | null {
  try {
    const raw = safeStorage()?.getItem(`${SEEN_PREFIX}${token}`);
    return raw ? (JSON.parse(raw) as SeenLink) : null;
  } catch {
    return null;
  }
}

export function rememberLink(token: string, seen: SeenLink): void {
  safeStorage()?.setItem(`${SEEN_PREFIX}${token}`, JSON.stringify(seen));
}

/** Rebind every link filed under this exact group-scoped session. */
export function replaceSessionAliases(previous: string, next: string): void {
  const s = safeStorage();
  if (!s || previous === next) return;
  for (let i = 0; i < s.length; i++) {
    const key = s.key(i);
    if (key?.startsWith(PREFIX) && s.getItem(key) === previous) s.setItem(key, next);
  }
}
