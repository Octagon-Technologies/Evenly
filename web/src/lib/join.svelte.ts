/**
 * The group invite page's state (`/j/:token`, `marketing/Join.svelte`): join a group from its link with
 * no app and no account. Mockup: `design/web-group-join-mockup.html`.
 *
 * It is the bill claim flow's identity half and nothing else. Joining creates the same placeholder
 * member and group-scoped session as naming yourself on a bill, so the guest is recognised later on any
 * bill link in the group. Once joined, `Join.svelte` hands the session to the group page
 * (`group.svelte.ts`, docs/features/web-group-page.md).
 *
 * No optimistic writes (spec §6): `busy` while a write is in flight and an `error` that says it did not
 * land, never a "you're in" that is not true.
 */

import { ApiError, api, inviteApi, type Candidate, type GroupView, type InviteHeader } from './api.ts';
import { clearInviteSession, joinedLinks, replaceSessionAliases, saveInviteSession, seenLink, tokenForGroup, tokenForInvite } from './session.ts';
import { capture } from './analytics.ts';
import { takeView } from './prefetch.ts';

export type JoinPhase =
  | 'loading'
  | 'pick_name'
  | 'name_entry'
  | 'joined'
  | 'claimed_elsewhere'
  | 'gone'
  | 'failed';

export type JoinNameResult =
  | { kind: 'blocked'; suggestions: string[] }
  | { kind: 'suggestion'; candidate: Candidate }
  | { kind: 'joined' }
  | { kind: 'error' };

export class JoinStore {
  phase = $state<JoinPhase>('loading');
  header = $state<InviteHeader | null>(null);
  candidates = $state<Candidate[]>([]);
  /** Who this browser is in the group, once joined or recognised. */
  me = $state<string | null>(null);
  /** True when this visit recognised an earlier join rather than making a new one. */
  returning = $state(false);
  switching = $state(false);
  busy = $state(false);
  error = $state<string | null>(null);

  readonly token: string;
  #sessionToken: string | null = null;
  /** The group as the one-call open read it, handed to the group page so it draws without asking again.
   *  Plain, not `$state`: it is read once, when the group page's store is made. */
  initialView: GroupView | null = null;

  constructor(token: string) {
    this.token = token;
  }

  /** "Andrew, Mary and 3 others": who is already in the group, for the header's proof line. */
  get whoLine(): string | null {
    const h = this.header;
    if (!h || h.memberCount === 0) return null;
    const names = h.memberNames.slice(0, 2);
    const rest = h.memberCount - names.length;
    if (rest <= 0) return names.join(' and ');
    return `${names.join(', ')} and ${rest} ${rest === 1 ? 'other' : 'others'}`;
  }

  /** The browser's group session, once joined or recognised; the group page reads and writes with it. */
  get sessionToken(): string | null {
    return this.#sessionToken;
  }

  /**
   * Re-reads the "Are any of these you?" list without leaving it, so an expense or payment added since
   * it opened shows on the right name. Called on focus, never on a timer: `invite-resolve` is rate
   * limited per caller, and a poll would spend that on a page left open.
   */
  async refreshCandidates(): Promise<void> {
    if (this.busy || this.phase !== 'pick_name') return;
    try {
      const res = await inviteApi.resolve(this.token, this.switching ? null : this.#sessionToken);
      if (res.state === 'pick_name' && this.phase === 'pick_name') this.candidates = res.candidates.filter(c => !this.switching || c.userId !== this.initialView?.me.userId);
    } catch {
      // A background read; the list already on screen still works.
    }
  }

  async load(): Promise<void> {
    this.phase = 'loading';
    this.error = null;
    this.initialView = null;
    if (await this.#openKnownGuest()) return;
    try {
      const stored = tokenForInvite(this.token);
      let res = await inviteApi.resolve(this.token, stored);
      this.#sessionToken = stored;
      // The group filing is the name picked last on any of this group's pages (a bill link included), so it
      // wins over this invite's own filing when the two differ.
      const byGroup = tokenForGroup(res.header.groupName);
      if (byGroup && byGroup !== stored) {
        const second = await inviteApi.resolve(this.token, byGroup);
        if (second.state === 'welcome_back' || second.state === 'claimed_elsewhere') {
          res = second;
          this.#sessionToken = byGroup;
        }
      }
      this.header = res.header;
      capture('invite_page_viewed', { state: res.state });
      switch (res.state) {
        case 'welcome_back':
          this.me = res.identity.name;
          this.returning = true;
          if (this.#sessionToken) saveInviteSession(this.token, res.header.groupName, this.#sessionToken);
          this.phase = 'joined';
          break;
        case 'claimed_elsewhere':
          this.phase = 'claimed_elsewhere';
          break;
        case 'pick_name':
          this.candidates = res.candidates;
          this.start();
          break;
        case 'name_entry':
          this.candidates = [];
          this.start();
          break;
      }
    } catch (e) {
      this.phase = e instanceof ApiError && e.isTerminal ? 'gone' : 'failed';
    }
  }

  /**
   * A returning guest in one call: `group-view` with the session this browser already holds. That call proves
   * everything `invite-resolve` would (the link is live, the session is, and whether the name now belongs to
   * an account), so asking `invite-resolve` first only made the guest wait twice. Links are not rotated or
   * revoked (owner, 2026-12-18), so a held session is almost always still good.
   *
   * The group-name filing is tried first, as the full path below lets it win: it is the name picked last on
   * any of this group's pages. The group's name comes from what this browser last saw of the link
   * (`seenLink`), since nothing has been asked yet. A session the server no longer accepts falls through to
   * the next one and then to the full path, which asks "Who are you?" exactly as before. Network and server
   * errors also fall through, so the full path reports them as it always has.
   *
   * True when it settled the page.
   */
  async #openKnownGuest(): Promise<boolean> {
    const name = seenLink(this.token)?.name;
    const tries = [name ? tokenForGroup(name) : null, tokenForInvite(this.token)];
    for (const session of [...new Set(tries)]) {
      if (!session) continue;
      let view: GroupView;
      try {
        view = await takeView(this.token, session);
      } catch (e) {
        if (e instanceof ApiError && e.code === 'SESSION_REQUIRED') continue;
        if (e instanceof ApiError && e.isTerminal) {
          this.phase = 'gone';
          return true;
        }
        return false;
      }
      this.#sessionToken = session;
      this.header = {
        groupName: view.header.groupName,
        emoji: view.header.emoji,
        memberCount: view.members.length,
        memberNames: [],
      };
      capture('invite_page_viewed', { state: view.readOnly ? 'claimed_elsewhere' : 'welcome_back' });
      if (view.readOnly) {
        this.phase = 'claimed_elsewhere';
        return true;
      }
      saveInviteSession(this.token, view.header.groupName, session);
      this.me = view.me.name;
      this.returning = true;
      this.initialView = view;
      this.phase = 'joined';
      return true;
    }
    return false;
  }

  /**
   * The first screen for a new guest: recognition first when the group has names nobody has claimed.
   * There is no separate "You're invited" landing (removed 2026-12-12): "Who are you?" carries the group's
   * proof itself, so a guest is asked one thing, once.
   */
  start(): void {
    this.error = null;
    this.phase = this.candidates.length > 0 ? 'pick_name' : 'name_entry';
  }

  async claim(placeholderUserId: string): Promise<boolean> {
    if (this.switching && this.busy) return false;
    if (this.switching && placeholderUserId === this.initialView?.me.userId) {
      this.keepName();
      return false;
    }
    return this.#write(async () => {
      const res = await inviteApi.claim(this.token, placeholderUserId);
      if (!res.won) {
        this.error = 'Someone just picked that name on another phone. If it really is you, try again in a moment.';
        return false;
      }
      await this.#joined(res.sessionToken, res.name, 'claimed_existing');
      return true;
    }, false);
  }

  async submitName(name: string, force = false): Promise<JoinNameResult> {
    if (this.switching && this.busy) return { kind: 'error' };
    return this.#write<JoinNameResult>(async () => {
      const res = await inviteApi.name(this.token, name, force);
      if ('blocked' in res) return { kind: 'blocked', suggestions: res.suggestions };
      if ('suggestion' in res) return { kind: 'suggestion', candidate: res.suggestion };
      await this.#joined(res.sessionToken, res.name, 'new_name');
      return { kind: 'joined' };
    }, { kind: 'error' });
  }

  /** "Not <name>? Use a different name": forget this browser's identity and start over. */
  async forget(): Promise<void> {
    if (this.header) clearInviteSession(this.token, this.header.groupName);
    this.#sessionToken = null;
    this.me = null;
    this.returning = false;
    await this.load();
  }

  async changeName(sessionToken: string, view: GroupView | null): Promise<void> {
    if (this.busy || this.switching || !this.me) return;
    this.#sessionToken = sessionToken;
    this.initialView = view;
    await this.#write(async () => {
      const res = await inviteApi.resolve(this.token, null);
      if (res.state !== 'pick_name' && res.state !== 'name_entry') return;
      this.header = res.header;
      this.candidates = res.state === 'pick_name' ? res.candidates.filter(c => c.userId !== view?.me.userId) : [];
      this.switching = true;
      this.phase = 'pick_name';
    }, undefined);
  }

  keepName(): void {
    if (!this.switching || this.busy) return;
    this.switching = false;
    this.phase = 'joined';
    this.error = null;
  }

  async #joined(sessionToken: string, name: string, how: string): Promise<void> {
    if (this.switching && this.#sessionToken) {
      const billToken = Object.values(this.initialView?.billTokens ?? {})[0]
        ?? joinedLinks().find(link => link.kind === 'bill' && link.sessionToken === this.#sessionToken)?.token;
      if (billToken) {
        try { await api.release(billToken, this.#sessionToken); } catch { /* Replace the browser binding anyway. */ }
      }
    }
    if (this.switching && this.#sessionToken) replaceSessionAliases(this.#sessionToken, sessionToken);
    this.switching = false;
    this.#sessionToken = sessionToken;
    this.initialView = null;
    this.me = name;
    this.returning = false;
    if (this.header) saveInviteSession(this.token, this.header.groupName, sessionToken);
    capture('invite_joined_web', { how });
    this.phase = 'joined';
  }

  async #write<T>(run: () => Promise<T>, fallback: T): Promise<T> {
    this.busy = true;
    this.error = null;
    try {
      return await run();
    } catch (e) {
      if (e instanceof ApiError && e.isTerminal) {
        this.phase = 'gone';
      } else {
        this.error = e instanceof ApiError && e.code === 'NETWORK'
          ? "That didn't go through. Check your connection and try again."
          : "That didn't go through. Try again.";
      }
      return fallback;
    } finally {
      this.busy = false;
    }
  }
}
