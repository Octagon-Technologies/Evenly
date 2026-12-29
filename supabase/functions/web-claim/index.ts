// Evenly web claim (WEB_CLAIM_SPEC.md). Lets a guest with no app and no account claim what they ate
// from a QR on the payer's phone. This is the ENTIRE security boundary for that flow: the browser
// bundle ships no Supabase client and no anon key (spec §4.1) — every guest read and write goes
// through this one function, which holds the service key and does its own authorisation per request,
// scoped to exactly the one bill its token names (spec §4.3). If a future change has the browser
// talking to PostgREST directly, this feature has become a data breach.
//
// Routing: one function, many actions, dispatched on the LAST path segment (works whether the caller
// hits `.../web-claim/resolve` or `.../web-claim/resolve/`) since Supabase edge functions don't do
// framework-level sub-routing. Every action is POST with a JSON body carrying `token` (the 128-bit
// base62 bill token from the QR/URL) — never the plaintext session id in a cookie, since identity here
// is a `localStorage` token the client sends explicitly (spec §2.2), not an HTTP session.
//
// Deferred out of this pass: payer-role assignment (`expenses.payer_user_id` is Zone 2 of the
// `merge_expense` causal-version model — needs its own careful pass, not a blind update) and the
// pending-item-edits APPROVAL side (that's the payer's in-app screen, build-order step 6). Proposing an
// edit (§3.6) IS implemented here; approving/rejecting it is not.

import { createClient, type SupabaseClient } from "https://esm.sh/@supabase/supabase-js@2";
import { compatibleScale } from "./moneyScale.ts";
import { callerIp, isRateLimited, recordSubmission } from "../_shared/rateLimit.ts";

function refreshForMoney(): Response {
  return err("BAD_REQUEST", 409, "Reload this page to use the correct currency amounts.");
}

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "content-type, apikey, authorization",
};

// ── Small helpers ──────────────────────────────────────────────────────────────────────────────

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...CORS_HEADERS },
  });
}

function err(code: string, status: number, detail?: string): Response {
  return json({ error: code, detail }, status);
}

function newId(): string {
  return crypto.randomUUID();
}

/** 128-bit random token, base62 — what goes in the QR/URL. Never stored; only its hash is.
 *  Rejection sampling, not `byte % 62`: 256 isn't a multiple of 62, so the modulo would make the first
 *  eight alphabet characters ~25% likelier than the rest. 22 chars clears 128 bits either way, so this
 *  is belt-and-braces rather than a live break — but a biased token generator is not a thing to leave
 *  in the one place that authorises a stranger to write to someone's bill. */
function newPlaintextToken(): string {
  const alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
  const limit = 256 - (256 % alphabet.length); // 248 — bytes at or above this are redrawn
  let out = "";
  while (out.length < 22) {
    for (const b of crypto.getRandomValues(new Uint8Array(32))) {
      if (b >= limit) continue;
      out += alphabet[b % alphabet.length];
      if (out.length === 22) break;
    }
  }
  return out;
}

async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(input));
  return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Trim, collapse internal whitespace, cap length — spec §3.2. */
function normalizeName(raw: string): string {
  return raw.trim().replace(/\s+/g, " ").slice(0, 40);
}

/** Case-insensitive, whitespace-normalized equality — spec §2.4. Deliberately NOT fuzzy (that's for
 *  suggesting an existing person, never for blocking — a false-positive block is a dead end). */
function namesExactlyMatch(a: string, b: string): boolean {
  return normalizeName(a).toLowerCase() === normalizeName(b).toLowerCase();
}

/** Plain Levenshtein distance, small-input dynamic program (names are short, no need to optimize). */
function levenshtein(a: string, b: string): number {
  const m = a.length, n = b.length;
  const dp: number[] = new Array(n + 1);
  for (let j = 0; j <= n; j++) dp[j] = j;
  for (let i = 1; i <= m; i++) {
    let prevDiag = dp[0];
    dp[0] = i;
    for (let j = 1; j <= n; j++) {
      const tmp = dp[j];
      dp[j] = a[i - 1] === b[j - 1] ? prevDiag : 1 + Math.min(prevDiag, dp[j], dp[j - 1]);
      prevDiag = tmp;
    }
  }
  return dp[n];
}

/** Suggests (never blocks) — normalized Levenshtein <= 2, or one string containing the other (spec §3.2). */
function namesFuzzyMatch(a: string, b: string): boolean {
  const na = normalizeName(a).toLowerCase();
  const nb = normalizeName(b).toLowerCase();
  if (na === nb) return false; // exact match is handled (and blocked) separately
  if (na.includes(nb) || nb.includes(na)) return true;
  return levenshtein(na, nb) <= 2;
}

function serviceClient(): SupabaseClient {
  return createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
}

// ── Link/session resolution — the one place every action proves its scope (spec §4.2, §4.3) ──────

interface LinkContext {
  link: { id: string; token_hash: string; expense_id: string; group_id: string; expires_at: number | null; revoked_at: number | null };
  expense: Record<string, unknown>;
  group: Record<string, unknown>;
}

/** Resolves a plaintext token to its bill link + expense + group, checking every gate in spec §4.2:
 *  exists, not revoked, not expired, bill not deleted, group not deleted. Returns a Response to send
 *  back verbatim on any failure, so callers can `if (ctx instanceof Response) return ctx;`. */
async function resolveLink(sb: SupabaseClient, token: string | undefined): Promise<LinkContext | Response> {
  if (!token) return err("BAD_REQUEST", 400, "token required");
  const tokenHash = await sha256Hex(token);
  const { data: link } = await sb.from("web_bill_links").select("*").eq("token_hash", tokenHash).maybeSingle();
  if (!link || link.revoked_at) return err("GONE", 404, "link revoked or unknown");

  // Both hang off the link alone, so they are read together: every guest call pays this lookup.
  const [{ data: expense }, { data: group }] = await Promise.all([
    sb.from("expenses").select("*").eq("id", link.expense_id).maybeSingle(),
    sb.from("groups").select("*").eq("id", link.group_id).maybeSingle(),
  ]);
  if (!expense || expense.deleted_at) return err("GONE", 404, "bill deleted");
  if (!group || group.deleted_at) return err("GONE", 404, "group deleted");

  if (link.expires_at !== null && link.expires_at <= Date.now()) return err("EXPIRED", 410);

  return { link, expense, group };
}

interface Session {
  id: string;
  user_id: string;
  /** The payer merged this placeholder into a real account in-app while the guest held the session
   *  (spec E10). The session still identifies her, but it is now READ-ONLY: post-merge her
   *  writes would land on a retired placeholder id and silently detach from the account they were just folded into. */
  claimedElsewhere: boolean;
}

/** A guest's `localStorage` token → the placeholder they are, scoped to the LINK's group (identity is
 *  group-scoped and durable, spec §2.2 — a long-dead Ramen-night link still recognises her at Sunday
 *  roast). Returns null (not a Response) when there's simply no session yet, which is a normal state,
 *  not an error.
 *
 *  The `claimedElsewhere` check lives HERE rather than in the landing action, because every write path
 *  has to inherit it. It previously sat in actionResolve alone, which meant `claim`, `join`, `edit` and
 *  `done` all kept writing as a placeholder that no longer existed as an independent person. */
async function resolveSession(
  sb: SupabaseClient,
  groupId: string,
  sessionToken: string | undefined,
): Promise<Session | null> {
  if (!sessionToken) return null;
  const tokenHash = await sha256Hex(sessionToken);
  const { data } = await sb
    .from("web_sessions")
    .select("id, user_id, revoked_at")
    .eq("group_id", groupId)
    .eq("token_hash", tokenHash)
    .maybeSingle();
  if (!data || data.revoked_at) return null;

  // `members` has no deleted_at: removal is status LEFT. A failed read must not look like "no session",
  // or one backend error signs every guest out of the group.
  const { data: member, error: memberError } = await sb
    .from("members")
    .select("status, placeholder_claim_completed_at")
    .eq("group_id", groupId).eq("user_id", data.user_id)
    .maybeSingle();
  if (memberError) throw new Error(`membership lookup failed: ${memberError.message}`);

  // A removed guest loses the session. A name claimed by an account keeps the limited
  // claimed-elsewhere state that every writer already refuses.
  if (!member || (member.status !== "ACTIVE" && !member.placeholder_claim_completed_at)) return null;

  await sb.from("web_sessions").update({ last_seen_at: Date.now() }).eq("id", data.id);
  return { id: data.id, user_id: data.user_id, claimedElsewhere: !!member?.placeholder_claim_completed_at };
}

/** The session gate every WRITE action runs: a session is required, and it must still be writable
 *  (spec E10, §4.4). Callers do `if (s instanceof Response) return s;`. */
function requireWritableSession(session: Session | null): Session | Response {
  if (!session) return err("SESSION_REQUIRED", 401);
  if (session.claimedElsewhere) return err("CLAIMED_ELSEWHERE", 409, "this name is now an account; the bill is read-only here");
  return session;
}

/** Ensures a `bill_participants` row exists for [userId] on [expenseId] — every identified guest is
 *  a participant of the bill they're claiming on, per spec §3.3's premise that the claim screen is
 *  participant-scoped, and `join_item_portion` refuses a joiner who isn't one. Idempotent (checked read
 *  then insert, not an upsert, since the row has no deterministic id convention shared with the app).
 *  Returns an error message, or null on success — a guest who silently isn't a participant can't join
 *  anything, and would be told nothing about why. */
async function ensureParticipant(
  sb: SupabaseClient, expenseId: string, groupId: string, userId: string, now: number,
): Promise<string | null> {
  const { data: existing } = await sb
    .from("bill_participants")
    .select("id")
    .eq("expense_id", expenseId)
    .eq("user_id", userId)
    .is("deleted_at", null)
    .maybeSingle();
  if (existing) return null;
  const { error } = await sb.from("bill_participants").insert({
    id: newId(), expense_id: expenseId, group_id: groupId, user_id: userId,
    created_at: now, updated_at: now,
  });
  // A concurrent request winning the same insert is success, not failure: the partial unique index on
  // (expense_id, user_id) where deleted_at is null is exactly what makes this idempotent under a race.
  if (error && error.code !== "23505") return error.message;
  return null;
}

// ── Rate limits (spec §4.5) ────────────────────────────────────────────────────────────────────

const MAX_WRITES_PER_MINUTE = 120;
const MAX_PLACEHOLDERS_PER_GROUP = 40; // spec says "per bill"; placeholders are group-scoped in the
                                        // schema (users.placeholder_group_id), so this enforces the
                                        // nearest real boundary — see supabase/AGENTS.md.

/** How long a `web_claim_write_log` row is worth keeping — a small multiple of the 60s window the rate
 *  check reads, enough that a clock skew between edge invocations can't prune a row still being counted. */
const RATE_LOG_RETENTION_MS = 5 * 60_000;

/** True if [tokenHash] has hit the per-token write budget. Best-effort, not fail-closed: this is abuse
 *  mitigation on a free-to-write endpoint, not a financial guardrail like receipt_scan_log's cost-bearing
 *  limit, so a rate-log hiccup should not itself lock a guest out of claiming their dinner. */
async function isWriteRateLimited(sb: SupabaseClient, tokenHash: string): Promise<boolean> {
  const oneMinuteAgo = Date.now() - 60_000;
  const { count, error } = await sb
    .from("web_claim_write_log")
    .select("id", { count: "exact", head: true })
    .eq("token_hash", tokenHash)
    .gt("created_at", oneMinuteAgo);
  if (error) return false;
  return (count ?? 0) >= MAX_WRITES_PER_MINUTE;
}

/** Records a write against the per-token budget, and drops that token's own rows older than the window
 *  it is measured over. Without the prune this table only ever grows: it is pure abuse-mitigation
 *  bookkeeping, nothing reads a row older than 60s. The delete is
 *  scoped to one token's expired rows — never a bare or prefix-wide DELETE (`supabase/AGENTS.md`). */
async function logWrite(sb: SupabaseClient, tokenHash: string, now: number) {
  await sb.from("web_claim_write_log").insert({ id: newId(), token_hash: tokenHash, created_at: now });
  await sb.from("web_claim_write_log").delete()
    .eq("token_hash", tokenHash)
    .lt("created_at", now - RATE_LOG_RETENTION_MS);
}

/** Wraps a write action with the rate check + write log, and the "exceeding a limit reads as expired,
 *  not an error" rule (spec §4.5) — this is what distinguishes an abuse block from a genuine failure to
 *  the guest, who has no way to tell them apart otherwise. [flagReason] is logged for the payer to see
 *  eventually (no dedicated flag table yet — console-logged, a real notification is a later increment). */
async function withWriteGuard(
  sb: SupabaseClient,
  ctx: LinkContext,
  action: () => Promise<Response>,
): Promise<Response> {
  return withTokenWriteGuard(sb, ctx.link.token_hash, `expense ${ctx.link.expense_id}`, action);
}

/** The write guard keyed on any token hash: a bill link's, or a group invite token's for the `/j/` join. */
async function withTokenWriteGuard(
  sb: SupabaseClient,
  tokenHash: string,
  scope: string,
  action: () => Promise<Response>,
): Promise<Response> {
  if (await isWriteRateLimited(sb, tokenHash)) {
    console.error(`web-claim: rate limit hit for token ${tokenHash.slice(0, 8)}… on ${scope}`);
    return err("EXPIRED", 410, "rate limited");
  }
  const result = await action();
  if (result.status < 400) await logWrite(sb, tokenHash, Date.now());
  return result;
}

// ── Header — what the guest sees before being asked for anything (spec §3.1) ──────────────────────

async function buildHeader(sb: SupabaseClient, ctx: LinkContext) {
  const { count: itemCount } = await sb
    .from("expense_items").select("id", { count: "exact", head: true })
    .eq("expense_id", ctx.link.expense_id).is("deleted_at", null);
  const { count: claimedCount } = await sb
    .from("bill_participants").select("id", { count: "exact", head: true })
    .eq("expense_id", ctx.link.expense_id).is("deleted_at", null).not("done_at", "is", null);
  const { count: participantCount } = await sb
    .from("bill_participants").select("id", { count: "exact", head: true })
    .eq("expense_id", ctx.link.expense_id).is("deleted_at", null);
  // A quick split is a hidden one-bill group (docs/features/one-time-splits.md): the page names who
  // paid instead of a group the guest never heard of.
  const kind = ctx.group.kind === "quick" ? "quick" : "group";
  let payerName: string | null = null;
  if (kind === "quick" && ctx.expense.payer_user_id) {
    const { data: payer } = await sb.from("users").select("display_name").eq("id", ctx.expense.payer_user_id).maybeSingle();
    payerName = (payer?.display_name as string | undefined)?.trim() || null;
  }
  return {
    kind,
    payerName,
    // A group bill's link opens its group once the guest has said who they are (owner, 2026-12-18): every
    // link into a group lands on the group, so the page needs the group's own link. Never for a quick split,
    // whose hidden group is the bill. The bill token already makes a group-scoped session, so this hands the
    // holder nothing their session does not already reach through the app's invite.
    groupToken: kind === "group" ? ((ctx.group.invite_token as string | null) ?? null) : null,
    groupName: ctx.group.name,
    title: ctx.expense.title,
    currency: ctx.expense.currency,
    // The page has to prove it is real BEFORE it asks for a name (spec §3.1), and a bill with no
    // amount on it proves nothing. This is the expense's own stored total, not a computed split —
    // no per-person money is ever returned by this function.
    totalSubunits: ctx.expense.amount_subunits ?? 0,
    itemCount: itemCount ?? 0,
    claimedCount: claimedCount ?? 0,
    participantCount: participantCount ?? 0,
  };
}

// ── Actions ─────────────────────────────────────────────────────────────────────────────────────

/** POST /web-claim/resolve — landing branch (spec §3.1). */
async function actionResolve(sb: SupabaseClient, body: { token?: string; sessionToken?: string }): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  const header = await buildHeader(sb, ctx);

  const session = await resolveSession(sb, ctx.link.group_id, body.sessionToken);
  if (session) {
    // E10: the payer may have claimed this placeholder in-app while the guest was mid-claim. The gate
    // itself is in resolveSession so that the write actions inherit it; here it only picks the screen.
    if (session.claimedElsewhere) return json({ state: "claimed_elsewhere", header });
    const { data: user } = await sb.from("users").select("id, display_name").eq("id", session.user_id).maybeSingle();
    const participantErr = await ensureParticipant(sb, ctx.link.expense_id, ctx.link.group_id, session.user_id, Date.now());
    if (participantErr) return err("BACKEND", 500, participantErr);
    return json({ state: "welcome_back", header, identity: { userId: user?.id, name: user?.display_name } });
  }

  const candidates = await pickableNames(sb, ctx.link.group_id);
  if (candidates.length === 0) return json({ state: "name_entry", header });
  return json({ state: "pick_name", header, candidates });
}

/** Everyone a visitor can say they are: the group's ACTIVE members, account holders included (spec §4.4),
 *  in joining order. A name already merged into an account is left out; that person is listed as the
 *  account. `claim_web_placeholder` re-checks the same rule when one is tapped. */
async function pickableNames(sb: SupabaseClient, groupId: string) {
  const { data: members, error } = await sb
    .from("members").select("user_id")
    .eq("group_id", groupId).eq("status", "ACTIVE").is("placeholder_claim_completed_at", null)
    .order("joined_at", { ascending: true });
  if (error) throw new Error(`member list failed: ${error.message}`);
  const ids = (members ?? []).map((m) => m.user_id as string);
  if (ids.length === 0) return [];
  const { data: users, error: usersError } = await sb
    .from("users").select("id, display_name, is_placeholder, placeholder_group_id").in("id", ids);
  if (usersError) throw new Error(`member names failed: ${usersError.message}`);
  const byId = new Map((users ?? []).map((u) => [u.id as string, u]));
  const pickable = ids.map((id) => byId.get(id))
    .filter((u) => u && (!u.is_placeholder || u.placeholder_group_id === groupId));
  return Promise.all(pickable.map((u) => withEvidence(sb, groupId, u as { id: string; display_name: string })));
}

/** Up to 2 of a person's own expenses as `{title, date, amount}` — the recognition evidence (spec
 *  §2.3, §4.6). Deliberately excludes balances; this is the minimum needed to make "is this you?"
 *  answerable, and it's the same information the group's own members already see. */
async function withEvidence(sb: SupabaseClient, groupId: string, person: { id: string; display_name: string }) {
  // Starts from this group's newest bills, not from the person's rows: an account holder has rows in many
  // groups, and scanning those first could miss this group entirely.
  const EVIDENCE_SCAN = 200;
  const { data: expenses } = await sb
    .from("expenses").select("id, title, expense_date, amount_subunits, currency, payer_user_id")
    .eq("group_id", groupId).is("deleted_at", null)
    .order("created_at", { ascending: false }).limit(EVIDENCE_SCAN);
  const ids = (expenses ?? []).map((e) => e.id as string);
  const on = new Set<string>();
  if (ids.length > 0) {
    // Every way a person can be on a bill: claimed or shared a line, holds an even/exact share, or paid it.
    // Counting only item claims made everyone on an evenly split bill read "no expenses yet".
    const rows = await Promise.all(["item_claims", "item_shares", "shares"].map((table) =>
      sb.from(table).select("expense_id").eq("user_id", person.id).is("deleted_at", null).in("expense_id", ids)
    ));
    for (const { data } of rows) for (const r of data ?? []) on.add(r.expense_id as string);
  }
  const mine = (expenses ?? []).filter((e) => on.has(e.id as string) || e.payer_user_id === person.id);
  const evidence = mine.slice(0, 2).map((e) => ({
    title: e.title as string, date: e.expense_date as string, amountSubunits: e.amount_subunits as number,
    currency: e.currency as string,
  }));
  return { userId: person.id, name: person.display_name, evidence, expenseCount: mine.length };
}

/** POST /web-claim/name — submit a chosen name (spec §3.2). Exact match blocks; fuzzy match suggests
 *  without blocking (only acted on when the client resubmits with `force: true`); otherwise creates a
 *  fresh placeholder + session + participant row in one go. */
async function actionName(
  sb: SupabaseClient,
  body: { token?: string; name?: string; force?: boolean },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withWriteGuard(sb, ctx, async () => {
    const name = normalizeName(body.name ?? "");
    if (!name) return err("BAD_REQUEST", 400, "name required");

    const { data: activeMembers } = await sb.from("members").select("user_id").eq("group_id", ctx.link.group_id).eq("status", "ACTIVE");
    const memberIds = (activeMembers ?? []).map((m) => m.user_id as string);
    if (memberIds.length === 0) return err("BAD_REQUEST", 400, "no active members");
    const { data: memberUsers } = await sb.from("users").select("id, display_name, is_placeholder").in("id", memberIds);

    const exact = (memberUsers ?? []).find((u) => namesExactlyMatch(u.display_name as string, name));
    if (exact) {
      const suffixes: string[] = [];
      for (let n = 2; suffixes.length < 3 && n < 10; n++) {
        const candidate = `${name} ${n}`;
        if (!(memberUsers ?? []).some((u) => namesExactlyMatch(u.display_name as string, candidate))) suffixes.push(candidate);
      }
      return json({ blocked: true, suggestions: suffixes });
    }

    if (!body.force) {
      const fuzzy = (memberUsers ?? []).find((u) => namesFuzzyMatch(u.display_name as string, name));
      if (fuzzy) {
        const evidence = await withEvidence(sb, ctx.link.group_id, { id: fuzzy.id as string, display_name: fuzzy.display_name as string });
        return json({ suggestion: evidence });
      }
    }

    const { count: placeholderCount } = await sb
      .from("users").select("id", { count: "exact", head: true })
      .eq("placeholder_group_id", ctx.link.group_id).eq("is_placeholder", true);
    if ((placeholderCount ?? 0) >= MAX_PLACEHOLDERS_PER_GROUP) return err("EXPIRED", 410, "too many placeholders");

    // The exact-match check above drives the UI (the block copy, the suffix suggestions); the RPC
    // re-takes the same decision under an advisory lock and does the four inserts in one transaction.
    // Both are needed: only the lock stops two guests typing "Purity" at once from both landing, and
    // only one transaction stops a mid-sequence failure leaving a named placeholder with no session —
    // unreachable by the browser that just made it, and offered to everyone else as evidence.
    const now = Date.now();
    const userId = newId();
    const sessionToken = newPlaintextToken();
    const { data: created, error: createErr } = await sb.rpc("create_web_placeholder", {
      p_group_id: ctx.link.group_id,
      p_expense_id: ctx.link.expense_id,
      p_name: name,
      p_user_id: userId,
      p_member_id: newId(),
      p_session_id: newId(),
      p_session_token_hash: await sha256Hex(sessionToken),
      p_participant_id: newId(),
      p_now: now,
    });
    if (createErr) return err("BACKEND", 500, createErr.message);
    if (!created.created) {
      // Lost the race to an identical name. Same screen as the pre-check block, so the guest sees one
      // consistent outcome rather than a failure they can't act on.
      return json({ blocked: true, suggestions: [`${name} 2`, `${name} 3`, `${name} 4`] });
    }

    return json({ created: true, userId, sessionToken, header: await buildHeader(sb, ctx) });
  });
}

/** POST /web-claim/claim-placeholder — "That's me" on the evidence list (spec §2.3 tier 2, §5.4). */
async function actionClaimPlaceholder(
  sb: SupabaseClient,
  body: { token?: string; placeholderUserId?: string },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withWriteGuard(sb, ctx, async () => {
    if (!body.placeholderUserId) return err("BAD_REQUEST", 400, "placeholderUserId required");
    const now = Date.now();
    // The RPC writes the winning session row itself, under the advisory lock that decides the race —
    // inserting it out here afterwards let two racers each be told they won (see schema.sql).
    const sessionToken = newPlaintextToken();
    const { data, error } = await sb.rpc("claim_web_placeholder", {
      p_group_id: ctx.link.group_id,
      p_placeholder_user_id: body.placeholderUserId,
      p_session_id: newId(),
      p_session_token_hash: await sha256Hex(sessionToken),
      p_now: now,
    });
    if (error) return err("BACKEND", 500, error.message);
    if (!data.won) return json({ won: false, winnerSessionId: data.winner_session_id });

    const participantErr = await ensureParticipant(sb, ctx.link.expense_id, ctx.link.group_id, body.placeholderUserId, now);
    if (participantErr) return err("BACKEND", 500, participantErr);

    const { data: user } = await sb.from("users").select("display_name").eq("id", body.placeholderUserId).maybeSingle();
    return json({ won: true, sessionToken, userId: body.placeholderUserId, name: user?.display_name, header: await buildHeader(sb, ctx) });
  });
}

/** POST /web-claim/bill — the claim list's raw data (spec §3.3, §4.3 read scope). Money is computed
 *  CLIENT-side by the ported TS allocator (spec §2.10, build-order step 4) — this only ever returns
 *  items/claims/shares/extras, never a computed total, so there is exactly one place split math lives. */
/** The group page reads an itemized bill with its `/j/` invite token plus `expenseId` and `sessionToken`
 *  (any member's session, read-only ones included, as `group-view` allows). A bill token needs neither. */
async function actionBill(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; expenseId?: unknown },
): Promise<Response> {
  const scope = await resolveBillScope(sb, body, { itemizedOnly: true });
  if (scope instanceof Response) return scope;
  const ctx = scope.ctx;
  if (scope.viaInvite && !(await resolveSession(sb, ctx.link.group_id, body.sessionToken))) {
    return err("SESSION_REQUIRED", 401);
  }
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return json(await buildBill(sb, ctx));
}

/** When the group last changed: `group_activity.bumped_at` in epoch ms, 0 if it never has. The app's
 *  realtime doorbell, read instead of subscribed to, since a guest cannot pass its membership RLS. */
async function activityVersion(sb: SupabaseClient, groupId: string): Promise<number> {
  const { data } = await sb.from("group_activity").select("bumped_at").eq("group_id", groupId).maybeSingle();
  return data?.bumped_at ? Date.parse(data.bumped_at as string) : 0;
}

// deno-lint-ignore no-explicit-any
type Row = Record<string, any>;

/** The bill's change log (spec §2.7) from `web_bill_changes`: the line log with `changedSince`/`canUndo`
 *  worked out by the same rule Undo enforces, the details/charges log, and the app's own edits. Every
 *  `pendingEdits` row has ALREADY moved the money in `items` (an edit applies on write), so it is never
 *  folded into the split; it exists so the guest can see what changed and undo it, and so E19 holds for
 *  the honest reason: her total includes her edit because the edit is real.
 *  Falls back to the plain line log when the RPC is not deployed yet, so this function can ship first. */
async function billChanges(sb: SupabaseClient, expenseId: string): Promise<{ pendingEdits: Row[]; webExpenseEdits: Row[]; expenseHistory: Row[] }> {
  const { data, error } = await sb.rpc("web_bill_changes", { p_expense_id: expenseId });
  if (!error && data) {
    return { pendingEdits: data.pendingEdits ?? [], webExpenseEdits: data.webExpenseEdits ?? [], expenseHistory: data.expenseHistory ?? [] };
  }
  const { data: pendingEdits } = await sb.from("pending_item_edits")
    .select("id, item_id, kind, proposed_label, proposed_quantity, proposed_unit_price_subunits, previous_label, previous_quantity, previous_unit_price_subunits, previous_line_total_subunits, proposed_by, proposed_at, decided_at, decided_by, decision")
    .eq("expense_id", expenseId).order("proposed_at");
  return { pendingEdits: pendingEdits ?? [], webExpenseEdits: [], expenseHistory: [] };
}

/** The bill page's one read, also returned by a serving save so the page needs no second round trip.
 *  `version` is read BEFORE the rows: a change landing in between then shows as a newer version on the
 *  next `version` check and is re-read, where reading it after would hide that change until the next one. */
async function buildBill(sb: SupabaseClient, ctx: LinkContext) {
  const version = await activityVersion(sb, ctx.link.group_id);
  const expenseId = ctx.link.expense_id;
  const [{ data: items }, { data: claims }, { data: shares }, { data: participants }, changes, { data: roster }] = await Promise.all([
    sb.from("expense_items").select("id, label, quantity, line_total_subunits, sort_order").eq("expense_id", expenseId).is("deleted_at", null).order("sort_order"),
    sb.from("item_claims").select("id, item_id, user_id, quantity").eq("expense_id", expenseId).is("deleted_at", null),
    sb.from("item_shares").select("id, item_id, user_id, portion_id, quantity, added_by").eq("expense_id", expenseId).is("deleted_at", null),
    sb.from("bill_participants").select("user_id, done_at").eq("expense_id", expenseId).is("deleted_at", null),
    billChanges(sb, expenseId),
    sb.from("members").select("user_id").eq("group_id", ctx.link.group_id).eq("status", "ACTIVE")
      .is("placeholder_claim_completed_at", null).order("joined_at", { ascending: true }),
  ]);
  const { pendingEdits, webExpenseEdits, expenseHistory } = changes;

  const participantIds = (participants ?? []).map((p) => p.user_id as string);
  const claimantIds = (claims ?? []).map((c) => c.user_id as string);
  const shareUserIds = (shares ?? []).map((s) => s.user_id as string);
  const proposerIds = [
    ...pendingEdits.flatMap((e) => [e.proposed_by, e.decided_by]),
    ...webExpenseEdits.flatMap((e) => [e.actorUserId, e.undoneByUserId]),
    ...expenseHistory.map((e) => e.actorUserId),
  ].filter(Boolean) as string[];
  const rosterIds = (roster ?? []).map((m) => m.user_id as string);
  const nameIds = Array.from(new Set([...participantIds, ...claimantIds, ...shareUserIds, ...proposerIds, ...rosterIds]));
  const { data: users } = nameIds.length
    ? await sb.from("users").select("id, display_name").in("id", nameIds)
    : { data: [] as Array<{ id: string; display_name: string }> };
  const namesByUser = Object.fromEntries((users ?? []).map((u) => [u.id, u.display_name]));

  let payer: { userId: string | null; name: string | null; app: string | null; handle: string | null } = {
    userId: (ctx.expense.payer_user_id as string) ?? null, name: null, app: null, handle: null,
  };
  if (ctx.expense.payer_user_id) {
    const { data: payerUser } = await sb
      .from("users").select("display_name, preferred_payment_app, venmo_handle, cashapp_handle, paypal_handle, zelle_handle")
      .eq("id", ctx.expense.payer_user_id).maybeSingle();
    if (payerUser) {
      const app = payerUser.preferred_payment_app as string | null;
      const handleByApp: Record<string, string | null> = {
        venmo: payerUser.venmo_handle, cashapp: payerUser.cashapp_handle,
        paypal: payerUser.paypal_handle, zelle: payerUser.zelle_handle,
      };
      payer = { userId: ctx.expense.payer_user_id as string, name: payerUser.display_name as string, app, handle: app ? handleByApp[app] ?? null : null };
    }
  }

  // An even or by-amount bill has no lines to claim: each person's share is already decided, so the
  // guest is shown her own share straight away (one-time-splits A3). Itemized bills keep this empty.
  let fixedShares: Array<{ userId: string; owedSubunits: number }> = [];
  if ((items ?? []).length === 0) {
    const { data: rows } = await sb
      .from("shares").select("user_id, share_owed_subunits")
      .eq("expense_id", expenseId).is("deleted_at", null);
    fixedShares = (rows ?? []).map((r) => ({ userId: r.user_id as string, owedSubunits: Number(r.share_owed_subunits) }));
  }

  return {
    version,
    fixedShares,
    expense: {
      id: ctx.expense.id, title: ctx.expense.title, currency: ctx.expense.currency,
      // The bill editor's details (Session 07): its base values for `bill-edit-once`.
      date: ctx.expense.expense_date ?? null, categoryId: ctx.expense.category_id ?? null,
      taxSubunits: ctx.expense.tax_subunits, gratuitySubunits: ctx.expense.gratuity_subunits,
      tipSubunits: ctx.expense.tip_subunits, tipSplitMode: ctx.expense.tip_split_mode,
      discountSubunits: ctx.expense.discount_subunits,
      // Rides proportionally like tax. Omitting it here would make the guest's instant total short by a
      // delivery fee while the app's total (which reads the same column) was right — the one thing the TS
      // port is never allowed to do (web/AGENTS.md: stale by a poll, never disagreeing).
      otherChargesSubunits: ctx.expense.other_charges_subunits,
      // The causal version the guest read, which she hands back when naming the payer (spec §5.5,
      // E25). It is a *base*, not a claim: the server decides whether it is still current.
      splitVersion: ctx.expense.split_version ?? 1,
    },
    items: items ?? [],
    claims: claims ?? [],
    shares: shares ?? [],
    pendingEdits,
    // The rest of the "Changes to this bill" card (Session 07): details/charges edits, one row per field
    // from a bill-editor save, and the app's own EDITED history rows (web mirrors left out). Empty until
    // `web_bill_changes` is deployed.
    webExpenseEdits,
    expenseHistory,
    participants: (participants ?? []).map((p) => ({ userId: p.user_id, name: namesByUser[p.user_id as string] ?? "Someone", doneAt: p.done_at })),
    // Everyone in the group, on this bill or not: who "Add someone" offers.
    groupMembers: rosterIds.map((id) => ({ userId: id, name: namesByUser[id] ?? "Someone" })),
    namesByUser,
    payer,
  };
}

/** POST /web-claim/version — `{ token }`: when the bill's or group's rows last changed, nothing else.
 *  The page asks this every few seconds and re-reads the bill or group only when the answer moves, so
 *  another person's change shows in about 3s at the cost of two tiny reads. Takes a bill or invite
 *  token; a revoked, expired or unknown one gets the same refusal as a full read. */
async function actionVersion(sb: SupabaseClient, body: { token?: string }): Promise<Response> {
  const token = body.token;
  if (typeof token !== "string" || !token) return err("BAD_REQUEST", 400, "token required");
  let groupId: string | null = null;
  if (INVITE_TOKEN_SHAPE.test(token)) {
    const { data: group } = await sb.from("groups").select("id").eq("invite_token", token).is("deleted_at", null).maybeSingle();
    groupId = (group?.id as string | undefined) ?? null;
  }
  if (!groupId) {
    const { data: link } = await sb
      .from("web_bill_links").select("group_id, revoked_at, expires_at")
      .eq("token_hash", await sha256Hex(token)).maybeSingle();
    if (!link || link.revoked_at) return err("GONE", 404, "link revoked or unknown");
    if (link.expires_at !== null && link.expires_at <= Date.now()) return err("EXPIRED", 410);
    groupId = link.group_id as string;
  }
  return json({ version: await activityVersion(sb, groupId!) });
}

/** POST /web-claim/claim — solo claim / unclaim a line (spec §2.6 "+ I had this"). Writes ONLY the
 *  caller's own `item_claims` row — the partition invariant holds by construction here, same as the
 *  app's `setClaim`. Joining someone ELSE's claim is a different action: see actionJoin. */
async function actionClaim(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; itemId?: string; quantity?: number },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.itemId) return err("BAD_REQUEST", 400, "itemId required");
    const { data: item } = await sb.from("expense_items").select("id").eq("id", body.itemId).eq("expense_id", ctx.link.expense_id).is("deleted_at", null).maybeSingle();
    if (!item) return err("BAD_REQUEST", 400, "item not on this bill");

    const now = Date.now();
    const quantity = body.quantity ?? 0;
    const claimId = `${body.itemId}__${session.user_id}`;
    if (quantity <= 0) {
      const { error } = await sb.from("item_claims").update({ deleted_at: now, updated_at: now }).eq("item_id", body.itemId).eq("user_id", session.user_id).is("deleted_at", null);
      if (error) return err("BACKEND", 500, error.message);
    } else {
      // Filtered to LIVE rows: `item_claims_item_user_active_uidx` is partial, so a tombstone and a live
      // row can coexist for one (item, user) and an unfiltered maybeSingle() errors on the pair, drops
      // to the deterministic id, and collides with the live legacy-id row.
      const { data: existing } = await sb.from("item_claims").select("id, row_version")
        .eq("item_id", body.itemId).eq("user_id", session.user_id).is("deleted_at", null).maybeSingle();
      const { error } = await sb.from("item_claims").upsert({
        id: existing?.id ?? claimId, item_id: body.itemId, expense_id: ctx.link.expense_id, group_id: ctx.link.group_id,
        user_id: session.user_id, quantity, deleted_at: null, updated_at: now,
        created_at: existing ? undefined : now, row_version: (existing?.row_version ?? 0) + 1,
      });
      if (error) return err("BACKEND", 500, error.message);
    }
    return json({ ok: true });
  });
}

/** POST /web-claim/share — declare who had a line together (spec §3.4, the share sheet).
 *
 *  `join` adds exactly one person: the caller. That is right for "＋ Add me", and useless for "who had
 *  the juice with you?", where a guest names people who are not holding a phone. So this walks the
 *  named members through `join_item_portion` **server-side**, caller first so the conversion of any
 *  existing solo claim happens once, then everyone else onto that same portion id.
 *
 *  The loop is sequential on purpose: each call reads the line's current assignment to decide whether
 *  it is converting a solo claim, creating a portion, or over-claiming, and running them concurrently
 *  would race that read against its own siblings.
 *
 *  Membership is checked against `bill_participants`, not taken on trust: a token authorises writes to
 *  THIS bill's claims (spec §4.3), never the invention of arbitrary user ids on someone else's plate. */
async function actionShare(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; itemId?: string; memberUserIds?: string[]; overClaimAck?: boolean },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.itemId) return err("BAD_REQUEST", 400, "itemId required");
    const { data: item } = await sb.from("expense_items").select("id").eq("id", body.itemId).eq("expense_id", ctx.link.expense_id).is("deleted_at", null).maybeSingle();
    if (!item) return err("BAD_REQUEST", 400, "item not on this bill");

    const requested = Array.from(new Set(body.memberUserIds ?? []));
    const { data: participants } = await sb
      .from("bill_participants").select("user_id").eq("expense_id", ctx.link.expense_id).is("deleted_at", null);
    const allowed = new Set((participants ?? []).map((p) => p.user_id as string));
    const unknown = requested.filter((id) => !allowed.has(id));
    if (unknown.length > 0) return err("BAD_REQUEST", 400, "not a participant of this bill");

    // The caller goes first so the portion exists (and any solo claim on the line is retired) before
    // anyone is added to it. Everyone else then names that portion explicitly.
    const members = [session.user_id, ...requested.filter((id) => id !== session.user_id)];
    let portionId: string | null = null;
    for (const userId of members) {
      const { data, error } = await sb.rpc("join_item_portion", {
        p_item_id: body.itemId,
        p_joiner_user_id: userId,
        p_portion_id: portionId,
        p_now: Date.now(),
        p_over_claim_ack: body.overClaimAck ?? false,
      });
      if (error) {
        if (error.message?.includes("OVERCLAIMED")) return err("OVERCLAIMED", 409, error.message);
        return err("BACKEND", 500, error.message);
      }
      portionId = data.portion_id as string;
    }
    return json({ ok: true, portionId, members });
  });
}

function isServingList(v: unknown): v is string[][] {
  return Array.isArray(v) && v.every((s) => Array.isArray(s) && s.every((u) => typeof u === "string"));
}

/** `expected` is what a servings sheet showed: `{ quantity, slots }`. Absent from older pages. */
type ExpectedServings = { quantity: number; slots: string[][] };

function readExpected(v: unknown): ExpectedServings | null | Response {
  if (v === undefined || v === null) return null;
  const e = v as { quantity?: unknown; slots?: unknown };
  if (!Number.isInteger(e.quantity) || !isServingList(e.slots)) {
    return err("BAD_REQUEST", 400, "expected must be { quantity, slots }");
  }
  return { quantity: e.quantity as number, slots: e.slots };
}

/** The RPCs' STALE answer: nothing was written because the line moved since the sheet drew it. A 200 with
 *  `ok: false`, like a lost payer race: a state to redraw, not a failure to retry. */
function isStale(data: unknown): boolean {
  return (data as { reason?: unknown } | null)?.reason === "STALE";
}

/** POST /web-claim/servings — set who had each serving of a line, the app's "Assign each serving" sheet
 *  (decided 2026-12-10). The guest may assign any serving to anyone on the bill, as the app's phone
 *  holder can. `servings[i]` is the member list of serving i; an empty list leaves it unassigned. The
 *  whole line is rebuilt in one transaction by `set_web_item_servings`, which also checks membership.
 *
 *  Session 06 option C: `expected` is the `{ quantity, slots }` the sheet showed. If the line has moved
 *  since, nothing is written and the answer is `{ ok: false, stale: true, reason: "STALE", bill }`.
 *  While a line has more servings than its quantity, only a take-off is accepted, and a write without
 *  `expected` (an older page, which draws only `quantity` servings) is answered STALE too. `undo: true`
 *  puts one taken-off serving back, which may exceed the quantity. The new keys are forwarded only when
 *  sent, so older pages call the RPC exactly as before
 *  The group page sends its `/j/` invite token plus `expenseId` instead of a bill token (`resolveBillScope`). */
async function actionServings(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; expenseId?: unknown; itemId?: string; servings?: unknown;
    expected?: unknown; undo?: unknown;
  },
): Promise<Response> {
  const scope = await resolveBillScope(sb, body, { itemizedOnly: true });
  if (scope instanceof Response) return scope;
  const ctx = scope.ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withTokenWriteGuard(sb, scope.tokenHash, `expense ${ctx.link.expense_id}`, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.itemId) return err("BAD_REQUEST", 400, "itemId required");
    const servings = body.servings;
    if (!isServingList(servings)) {
      return err("BAD_REQUEST", 400, "servings must be a list of member lists");
    }
    const expected = readExpected(body.expected);
    if (expected instanceof Response) return expected;
    if (body.undo !== undefined && typeof body.undo !== "boolean") return err("BAD_REQUEST", 400, "undo must be a boolean");
    const args: Record<string, unknown> = {
      p_expense_id: ctx.link.expense_id,
      p_item_id: body.itemId,
      p_servings: servings,
      p_actor: session.user_id,
      p_now: Date.now(),
    };
    if (expected) {
      args.p_expected_servings = expected.slots;
      args.p_expected_quantity = expected.quantity;
    }
    if (body.undo === true) args.p_undo = true;
    const { data, error } = await sb.rpc("set_web_item_servings", args);
    if (error) {
      if (error.message?.includes("past the quantity") || error.message?.includes("only taking one off")) {
        return err("OVER_QUANTITY", 409, error.message);
      }
      if (error.message?.includes("not a participant") || error.message?.includes("not on this bill") ||
          error.message?.includes("more servings") || error.message?.includes("member lists") ||
          error.message?.includes("undo needs")) {
        return err("BAD_REQUEST", 400, error.message);
      }
      return err("BACKEND", 500, error.message);
    }
    // The fresh bill rides back with the save, so the page never spends a second round trip re-reading it.
    // A STALE answer carries it too: an older page reads `bill` and simply redraws.
    if (isStale(data)) return json({ ok: false, stale: true, reason: "STALE", bill: await buildBill(sb, ctx) });
    return json({ ok: true, bill: await buildBill(sb, ctx) });
  });
}

/** POST /web-claim/leave — take myself off a line (spec §2.7 "the person affected can remove you",
 *  E12). The mirror of `join`, and deliberately NOT an RPC: leaving touches only the caller's OWN
 *  `item_claims` / `item_shares` rows, so the partition invariant `join_item_portion` exists to
 *  protect is never in play. A portion left with one member is a solo assignment expressed as a
 *  one-member slice, which the split engine already bills correctly.
 *
 *  Without this, "＋ Add me" is a one-way door: a guest who joins the wrong plate can undo a solo
 *  claim but never a share, and §2.7's promise that joining is "reversible by the affected person"
 *  is only half true. */
async function actionLeave(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; itemId?: string },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.itemId) return err("BAD_REQUEST", 400, "itemId required");
    const { data: item } = await sb.from("expense_items").select("id").eq("id", body.itemId).eq("expense_id", ctx.link.expense_id).is("deleted_at", null).maybeSingle();
    if (!item) return err("BAD_REQUEST", 400, "item not on this bill");

    // Soft-delete only, and scoped to this one (item, user) pair — never a bare delete, per
    // `supabase/AGENTS.md`. Both tables in one action because "take me off this line" is one gesture
    // to the guest whether she got there by claiming or by joining.
    const now = Date.now();
    const [claimRes, shareRes] = await Promise.all([
      sb.from("item_claims").update({ deleted_at: now, updated_at: now })
        .eq("item_id", body.itemId).eq("user_id", session.user_id).is("deleted_at", null),
      sb.from("item_shares").update({ deleted_at: now, updated_at: now })
        .eq("item_id", body.itemId).eq("user_id", session.user_id).is("deleted_at", null),
    ]);
    if (claimRes.error) return err("BACKEND", 500, claimRes.error.message);
    if (shareRes.error) return err("BACKEND", 500, shareRes.error.message);
    return json({ ok: true });
  });
}

/** POST /web-claim/join — join a line someone else already claimed (spec §2.6 "+ Add me", §3.5, §5.3).
 *  The one write a guest's session cannot make itself; delegates entirely to `join_item_portion`. */
async function actionJoin(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; itemId?: string; portionId?: string; overClaimAck?: boolean },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.itemId) return err("BAD_REQUEST", 400, "itemId required");
    const { data: item } = await sb.from("expense_items").select("id").eq("id", body.itemId).eq("expense_id", ctx.link.expense_id).is("deleted_at", null).maybeSingle();
    if (!item) return err("BAD_REQUEST", 400, "item not on this bill");

    const { data, error } = await sb.rpc("join_item_portion", {
      p_item_id: body.itemId,
      p_joiner_user_id: session.user_id,
      p_portion_id: body.portionId ?? null,
      p_now: Date.now(),
      p_over_claim_ack: body.overClaimAck ?? false,
    });
    if (error) {
      if (error.message?.includes("OVERCLAIMED")) return err("OVERCLAIMED", 409, error.message);
      return err("BACKEND", 500, error.message);
    }
    return json({ ok: true, portionId: data.portion_id, quantity: data.quantity, members: data.members });
  });
}

/** POST /web-claim/edit — add/relabel/reprice/requantify/remove a line (spec §2.7, §3.6).
 *
 *  **It applies.** There is no approval gate and no waiting state: the edit lands on `expense_items` and
 *  the log row lands stamped `APPLIED`, both inside `apply_web_bill_edit`'s single transaction. The
 *  payer is *told*, and anyone on the bill can undo (see `actionUndoEdit`).
 *
 *  Nothing here writes `expenses` or `expense_items` directly, and that is not stylistic. This function
 *  has a service key and no `auth.uid()`, so it cannot go through `merge_expense`; a blind update that
 *  skipped the causal `split_version` bump would be silently reverted by the payer's next push. The RPC
 *  is the only place that write is expressed. See `WEB_CLAIM_SPEC.md` §5.8.
 *  The group page sends its `/j/` invite token plus `expenseId` instead of a bill token (`resolveBillScope`). */
async function actionEdit(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; expenseId?: unknown; kind?: string; itemId?: string;
    label?: string; quantity?: number; unitPriceSubunits?: number; requestId?: string; expected?: unknown;
  },
): Promise<Response> {
  const scope = await resolveBillScope(sb, body, { itemizedOnly: true });
  if (scope instanceof Response) return scope;
  const ctx = scope.ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withTokenWriteGuard(sb, scope.tokenHash, `expense ${ctx.link.expense_id}`, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    const kind = body.kind;
    if (!kind || !["ADD", "RELABEL", "REPRICE", "REQUANTITY", "REMOVE"].includes(kind)) return err("BAD_REQUEST", 400, "invalid kind");
    if (kind !== "ADD" && !body.itemId) return err("BAD_REQUEST", 400, "itemId required");

    if (kind === "ADD") {
      if (!body.requestId) return err("BAD_REQUEST", 409, "Reload this bill to add a dish.");
      const { data, error } = await sb.rpc("add_web_dish_once", {
        p_group_id: ctx.link.group_id, p_expense_id: ctx.link.expense_id, p_actor: session.user_id,
        p_request_id: body.requestId, p_label: body.label ?? null, p_quantity: body.quantity ?? 1,
        p_unit_price_subunits: body.unitPriceSubunits ?? null, p_now: Date.now(),
      });
      if (error) return err(error.code === "22023" ? "BAD_REQUEST" : "BACKEND", error.code === "22023" ? 400 : 500);
      return json({ ok: true, editId: data.edit_id, itemId: data.item_id });
    }

    // `previous_*` are captured inside the RPC, from the row as it stands at that instant, rather than
    // sent from here: they are what Undo restores, so a value that took a round trip through a browser
    // would let a stale client restore the wrong price.
    // `expected` (the servings sheet's "Make it N servings again") routes through the checked twin, which
    // writes nothing if the line moved since the sheet drew it. Older pages never send it.
    const expected = readExpected(body.expected);
    if (expected instanceof Response) return expected;
    const args: Record<string, unknown> = {
      p_expense_id: ctx.link.expense_id,
      p_group_id: ctx.link.group_id,
      p_kind: kind,
      p_item_id: body.itemId ?? null,
      p_label: body.label ?? null,
      p_quantity: body.quantity ?? null,
      p_unit_price_subunits: body.unitPriceSubunits ?? null,
      p_actor: session.user_id,
      p_now: Date.now(),
    };
    if (expected) {
      args.p_expected_servings = expected.slots;
      args.p_expected_quantity = expected.quantity;
    }
    const { data, error } = await sb.rpc(expected ? "apply_web_bill_edit_checked" : "apply_web_bill_edit", args);
    if (error) {
      if (error.message?.includes("item not on this bill")) return err("BAD_REQUEST", 400, error.message);
      return err("BACKEND", 500, error.message);
    }
    if (isStale(data)) return json({ ok: false, stale: true, reason: "STALE" });
    return json({ ok: true, editId: data.edit_id, itemId: data.item_id });
  });
}

// ── Session 07: the bill editor's one save, "Add what's missing", and Undo from either page ─────────

const REQUEST_ID_SHAPE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The bill an action names, from either a `/b/`/`/s/` bill token (its own bill; an `expenseId`, if sent,
 *  must be that bill) or a `/j/` group invite token plus `expenseId` (any bill of that group: the group
 *  page reads and edits an itemized bill through the same actions). `tokenHash` is the write-rate key, the
 *  same one `withWriteGuard` / `withGroupWriter` use for that token. `itemizedOnly` refuses a non-itemized
 *  bill on the invite path only: a bill token resolves exactly as it always has, so older pages see no
 *  change. The caller still checks the session; the invite proves only which group. */
async function resolveBillScope(
  sb: SupabaseClient,
  body: { token?: string; expenseId?: unknown },
  opts: { itemizedOnly?: boolean } = {},
): Promise<{ ctx: LinkContext; tokenHash: string; viaInvite: boolean } | Response> {
  const token = body.token;
  if (typeof token === "string" && INVITE_TOKEN_SHAPE.test(token)) {
    const invite = await resolveInvite(sb, token);
    if (!(invite instanceof Response)) {
      if (typeof body.expenseId !== "string" || !body.expenseId) return err("BAD_REQUEST", 400, "expenseId required");
      const [{ data: expense }, { data: group }] = await Promise.all([
        sb.from("expenses").select("*").eq("id", body.expenseId).maybeSingle(),
        sb.from("groups").select("*").eq("id", invite.group.id).maybeSingle(),
      ]);
      if (!expense || expense.deleted_at || expense.group_id !== invite.group.id) return err("GONE", 404, "bill deleted");
      if (!group || group.deleted_at) return err("GONE", 404, "group deleted");
      if (opts.itemizedOnly && expense.split_mode !== "ITEMIZED") return err("UNSUPPORTED", 409, "this bill has no lines");
      return {
        ctx: {
          link: { id: "", token_hash: invite.tokenHash, expense_id: expense.id as string, group_id: invite.group.id, expires_at: null, revoked_at: null },
          expense, group,
        },
        tokenHash: invite.tokenHash,
        viaInvite: true,
      };
    }
  }
  const ctx = await resolveLink(sb, token);
  if (ctx instanceof Response) return ctx;
  if (body.expenseId != null && body.expenseId !== ctx.link.expense_id) return err("FORBIDDEN", 403, "this link is for one bill");
  return { ctx, tokenHash: ctx.link.token_hash, viaInvite: false };
}

/** A bill write from either page: scope, rate limit, then a writable session in that bill's group. */
async function withBillWriter(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; expenseId?: unknown },
  action: (ctx: LinkContext, session: Session) => Promise<Response>,
): Promise<Response> {
  const scope = await resolveBillScope(sb, body);
  if (scope instanceof Response) return scope;
  return withTokenWriteGuard(sb, scope.tokenHash, `expense ${scope.ctx.link.expense_id}`, async () => {
    const session = requireWritableSession(await resolveSession(sb, scope.ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    return action(scope.ctx, session);
  });
}

/** `buildBill` after a write that may have changed the expense row itself (title, payer, charges, total). */
async function freshBill(sb: SupabaseClient, ctx: LinkContext) {
  const { data: expense } = await sb.from("expenses").select("*").eq("id", ctx.link.expense_id).maybeSingle();
  return buildBill(sb, { ...ctx, expense: expense ?? ctx.expense });
}

function isWhole(v: unknown): v is number {
  return typeof v === "number" && Number.isSafeInteger(v);
}

/** POST /web-claim/bill-edit-once — the bill editor's Save (Session 07): details, payer, charges and every
 *  line in one transaction, via `apply_web_bill_edits_once`. Body: `{ token, sessionToken, requestId,
 *  expenseId?, baseSplitVersion, details?: { title?, date?, categoryId?, payerId? }, charges?: { tax?,
 *  gratuity?, other?, tip?, discount? }, lines?: [...] }`, each detail and charge `{ value, base }`, each line
 *  `{ op: add|edit|remove, itemId?, label?, quantity?, unitSubunits? | lineTotalSubunits?, base? }`.
 *  The RPC validates the values; this only checks the envelope. Answers, all 200 except a dead link:
 *  `{ ok: true, changed, splitVersion, editIds, expenseEditIds, addedItemIds, bill }`;
 *  `{ ok: false, reason: "STALE", conflicts, current, bill }` (nothing written; re-apply against `current`,
 *  the same request id may be reused); `{ ok: false, reason: INVALID|NOT_A_MEMBER|UNSUPPORTED|REQUEST_REUSED,
 *  detail?, bill }`; `{ ok: false, reason: "PAYMENTS", payments, bill }` when people have paid the old payer:
 *  send the same edit with `details.payerId.voidPaymentIds` holding every listed id to remove them. A replayed request id answers what the first one did, with a fresh `bill`. */
async function actionBillEditOnce(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; expenseId?: string; requestId?: unknown; baseSplitVersion?: unknown;
    details?: unknown; charges?: unknown; lines?: unknown;
  },
): Promise<Response> {
  return withBillWriter(sb, body, async (ctx, session) => {
    if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
    if (typeof body.requestId !== "string" || !REQUEST_ID_SHAPE.test(body.requestId)) {
      return err("BAD_REQUEST", 400, "requestId must be a UUID");
    }
    const isObject = (v: unknown) => v === undefined || v === null || (typeof v === "object" && !Array.isArray(v));
    if (!isObject(body.details) || !isObject(body.charges) || (body.lines != null && !Array.isArray(body.lines))) {
      return err("BAD_REQUEST", 400, "details and charges must be objects, lines a list");
    }
    if (body.baseSplitVersion != null && !isWhole(body.baseSplitVersion)) {
      return err("BAD_REQUEST", 400, "baseSplitVersion must be a whole number");
    }
    const { data, error } = await sb.rpc("apply_web_bill_edits_once", {
      p_expense_id: ctx.link.expense_id,
      p_group_id: ctx.link.group_id,
      p_actor: session.user_id,
      p_request_id: body.requestId,
      p_base_split_version: body.baseSplitVersion ?? null,
      p_details: body.details ?? null,
      p_charges: body.charges ?? null,
      p_lines: body.lines ?? [],
      p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    if (data.reason === "GONE") return err("GONE", 404, "bill deleted");
    const bill = await freshBill(sb, ctx);
    if (!data.ok) {
      return json({
        ok: false, reason: data.reason, detail: data.detail ?? null, conflicts: data.conflicts ?? [], current: data.current ?? null,
        ...(data.payments ? { payments: data.payments } : {}), bill,
      });
    }
    return json({
      ok: true, changed: data.changed, splitVersion: data.split_version,
      editIds: data.edit_ids ?? [], expenseEditIds: data.expense_edit_ids ?? [], addedItemIds: data.added_item_ids ?? [],
      bill,
    });
  });
}

/** POST /web-claim/add-line-once — "Add what's missing" step 1 (Session 07): a line with nobody on it, via
 *  `add_web_line_once`. Body: `{ token, sessionToken, requestId, expenseId?, label, quantity, unitSubunits? |
 *  lineTotalSubunits? }` (the line total wins when both are sent). Answers `{ ok: true, itemId, editId,
 *  bill }`, or 200 `{ ok: false, reason: INVALID|NOT_A_MEMBER|REQUEST_REUSED, detail?, bill }`. Step 2's
 *  assignment goes through `servings`. Older tabs keep `edit`/`add-once` kind ADD, which claims for them. */
async function actionAddLineOnce(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; expenseId?: string; requestId?: unknown; label?: unknown;
    quantity?: unknown; unitSubunits?: unknown; lineTotalSubunits?: unknown;
  },
): Promise<Response> {
  return withBillWriter(sb, body, async (ctx, session) => {
    if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
    if (typeof body.requestId !== "string" || !REQUEST_ID_SHAPE.test(body.requestId)) {
      return err("BAD_REQUEST", 400, "requestId must be a UUID");
    }
    if (typeof body.label !== "string" || !isWhole(body.quantity) ||
        (body.unitSubunits != null && !isWhole(body.unitSubunits)) ||
        (body.lineTotalSubunits != null && !isWhole(body.lineTotalSubunits))) {
      return err("BAD_REQUEST", 400, "label, a whole quantity and a whole price are required");
    }
    const { data, error } = await sb.rpc("add_web_line_once", {
      p_expense_id: ctx.link.expense_id,
      p_group_id: ctx.link.group_id,
      p_actor: session.user_id,
      p_request_id: body.requestId,
      p_label: body.label,
      p_quantity: body.quantity,
      p_unit_price_subunits: body.unitSubunits ?? null,
      p_line_total_subunits: body.lineTotalSubunits ?? null,
      p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    if (data.reason === "GONE") return err("GONE", 404, "bill deleted");
    const bill = await freshBill(sb, ctx);
    if (!data.ok) return json({ ok: false, reason: data.reason, detail: data.detail ?? null, bill });
    return json({ ok: true, itemId: data.item_id, editId: data.edit_id, bill });
  });
}

/** POST /web-claim/undo — take back a change to the bill (spec §2.7).
 *
 *  **Anyone on the bill may call this**, not only the person who made the change and not only the payer.
 *  That is the decision, not an oversight: an undo is itself an attributed entry in the log, undoing an
 *  already-undone change is a no-op, and the log is the tiebreak. A rights hierarchy here would
 *  re-import the adjudication model that dropping the approval gate removed.
 *
 *  Session-gated all the same — "anyone on the bill" means an identified guest, not an anonymous holder
 *  of the URL. Takes a bill token, or (Session 07) a group invite token plus `expenseId`. `editId` names a
 *  line change (`pending_item_edits`) or, since Session 07, a details/charges change (`web_expense_edits`),
 *  so the Changes card has one Undo. A later change to the same line or field answers
 *  `200 { ok: false, reason: "CHANGED_SINCE", changed: false, bill }` with nothing written. */
async function actionUndoEdit(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; editId?: string; expected?: unknown; expenseId?: string },
): Promise<Response> {
  return withBillWriter(sb, body, async (ctx, session) => {
    if (!body.editId) return err("BAD_REQUEST", 400, "editId required");
    const expected = readExpected(body.expected);
    if (expected instanceof Response) return expected;

    // Scoped to THIS bill before the RPC sees it: a token authorises writes to one expense (spec §4.3),
    // and the RPC takes only an edit id, so nothing else stops a guest naming a change on another bill.
    const [{ data: edit }, { data: fieldEdit }] = await Promise.all([
      sb.from("pending_item_edits").select("id").eq("id", body.editId).eq("expense_id", ctx.link.expense_id).maybeSingle(),
      sb.from("web_expense_edits").select("id").eq("id", body.editId).eq("expense_id", ctx.link.expense_id).maybeSingle(),
    ]);
    if (!edit && !fieldEdit) return err("BAD_REQUEST", 400, "change not on this bill");

    // With `expected` (the Undo of "Make it N servings again"), the checked twin writes nothing if the
    // line moved since the sheet drew it.
    const now = Date.now();
    const { data, error } = fieldEdit
      ? await sb.rpc("undo_web_expense_edit", {
        p_edit_id: body.editId, p_group_id: ctx.link.group_id, p_actor: session.user_id, p_now: now,
      })
      : expected
      ? await sb.rpc("undo_web_bill_edit_checked", {
        p_edit_id: body.editId,
        p_actor: session.user_id,
        p_now: now,
        p_expected_servings: expected.slots,
        p_expected_quantity: expected.quantity,
      })
      : await sb.rpc("undo_web_bill_edit", {
        p_edit_id: body.editId,
        p_actor: session.user_id,
        p_now: now,
      });
    if (error) return err("BACKEND", 500, error.message);
    if (isStale(data)) return json({ ok: false, stale: true, reason: "STALE", changed: false, bill: await freshBill(sb, ctx) });
    if (data.ok === false) return json({ ok: false, reason: data.reason ?? null, changed: false, bill: await freshBill(sb, ctx) });
    return json({ ok: true, changed: data.changed ?? false, bill: await freshBill(sb, ctx) });
  });
}

/** POST /web-claim/payer — "I paid for this" (spec §3.8, §5.5, E24, E25).
 *
 *  A guest may be named the payer of an existing bill. They may never create one, upload a receipt, or
 *  trigger OCR (spec §9) — nothing here does any of that.
 *
 *  `baseSplitVersion` is the version the guest's page last read, and the server decides whether it is
 *  still current. Two guests both tapping "I paid" is E25: the second one is causally stale, loses, and
 *  is told who the payer now is. That is a `200` with `ok: false`, not an error — losing a race you
 *  entered honestly is a state to explain, not a failure to retry. */
async function actionSetPayer(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; userId?: string; baseSplitVersion?: number },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    // Naming *someone else* the payer is allowed and is the same write; what is not allowed is naming a
    // user id that is not on this bill, which the RPC also refuses.
    const userId = body.userId ?? session.user_id;

    const { data, error } = await sb.rpc("set_web_bill_payer", {
      p_expense_id: ctx.link.expense_id,
      p_user_id: userId,
      p_base_split_version: body.baseSplitVersion ?? (ctx.expense.split_version as number) ?? 1,
      p_actor: session.user_id,
      p_now: Date.now(),
    });
    if (error) {
      if (error.message?.includes("not a participant")) return err("BAD_REQUEST", 400, error.message);
      return err("BACKEND", 500, error.message);
    }
    return json({
      ok: data.ok, stale: data.stale,
      payerUserId: data.payer_user_id, payerName: data.payer_name,
      splitVersion: data.split_version,
    });
  });
}

/** POST /web-claim/done — "I'm done" / undo (spec §2.6, §3.3, E31). A nudge-silencer, not a lock. */
async function actionDone(sb: SupabaseClient, body: { token?: string; sessionToken?: string; done?: boolean }): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    const now = Date.now();
    const { error } = await sb.from("bill_participants")
      .update({ done_at: body.done ? now : null, updated_at: now })
      .eq("expense_id", ctx.link.expense_id).eq("user_id", session.user_id).is("deleted_at", null);
    if (error) return err("BACKEND", 500, error.message);
    return json({ ok: true });
  });
}

/** POST /web-claim/release — "Not Purity? Use a different name" (spec E4, E5). Revokes this browser's
 *  session and hands back the landing branch, so the guest lands on the evidence list as an unknown
 *  visitor again. Spec E4 puts this on EVERY screen, and E5 (one phone passed around a table) calls it
 *  the most likely real failure — so it must be available whether or not the session is still writable,
 *  which is why it takes `resolveSession` directly rather than the writable gate.
 *
 *  It never touches the placeholder itself: identity is durable (§2.2), and her claims stay hers. All
 *  that ends is this browser's binding to her. */
async function actionRelease(sb: SupabaseClient, body: { token?: string; sessionToken?: string }): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withWriteGuard(sb, ctx, async () => {
    const session = await resolveSession(sb, ctx.link.group_id, body.sessionToken);
    if (!session) return json({ ok: true, released: false }); // already nobody — the desired end state
    const { error } = await sb.from("web_sessions").update({ revoked_at: Date.now() }).eq("id", session.id);
    if (error) return err("BACKEND", 500, error.message);
    return json({ ok: true, released: true });
  });
}

// ── Router ──────────────────────────────────────────────────────────────────────────────────────

// ── Invite preview (the /j/<token> landing) ────────────────────────────────────────────────────────
//
// The one action here that takes a GROUP invite token rather than a bill token, and the only one that is
// not bill-scoped. It returns the group's name and nothing else. Every outcome, including a malformed or
// unknown token, a deleted group, a rate-limited caller and a backend failure, is the same 200
// `{ "groupName": null | string }` shape, so the endpoint cannot be used to enumerate tokens and the
// page's fallback (generic invite copy) is the single path for everything that is not a clean hit.
// Rate limiting is per caller IP (hashed) through `public_write_log`, kind "invite-preview".

const INVITE_TOKEN_SHAPE = /^[0-9a-fA-F-]{32,40}$/;

async function actionInvitePreview(sb: SupabaseClient, body: { token?: string }, req: Request): Promise<Response> {
  const none = json({ groupName: null });
  const token = typeof body.token === "string" ? body.token : "";
  if (!INVITE_TOKEN_SHAPE.test(token)) return none;

  const principal = callerIp(req);
  if (await isRateLimited(sb, "invite-preview", principal)) return none;
  await recordSubmission(sb, "invite-preview", principal);

  const { data, error } = await sb.rpc("invite_preview_group_name", { p_token: token });
  if (error || typeof data !== "string" || data.trim() === "") return none;
  return json({ groupName: data });
}

// ── Group join from the invite link (the /j/<token> page, no app) ─────────────────────────────────
//
// The invite token already grants full membership through the app (`resolve_group_by_invite_token`), so
// these actions expose nothing it does not: the group's name, emoji and member first names, so the page
// can prove it is real before asking for a name, and its members with their recognition evidence, the
// same list the bill flow shows. Account holders are listed too (spec §4.4).
//
// Identity is the bill flow's: a placeholder `users` row plus an ACTIVE `members` row plus a group-scoped
// `web_sessions` row, created by the same two RPCs. A guest who joins here is recognised later on any
// bill link in the group. `resolve` is rate limited per caller IP; writes per invite token, like a bill link.

interface InviteContext {
  group: { id: string; name: string; emoji: string };
  tokenHash: string;
  /** Set when the caller came in on a bill link rather than the group invite: every group action is then
   *  confined to that one bill (web/AGENTS.md, "the bill page is one bill, one job"). */
  onlyExpenseId?: string;
}

/** The group behind either a `/j/` invite token or a `/b/`/`/s/` bill token. A bill token reaches the
 *  group actions only for its own bill, so a one-time bill's page can reuse the group page's bill screen
 *  (edit, pay part of it, see past payments) without opening the rest of the group. */
async function resolveGroupScope(sb: SupabaseClient, token: unknown): Promise<InviteContext | Response> {
  if (typeof token === "string" && INVITE_TOKEN_SHAPE.test(token)) {
    const invite = await resolveInvite(sb, token);
    if (!(invite instanceof Response)) return invite;
  }
  if (typeof token !== "string") return err("GONE", 404, "unknown link");
  const link = await resolveLink(sb, token);
  if (link instanceof Response) return link;
  return {
    group: { id: link.group.id as string, name: link.group.name as string, emoji: (link.group.emoji as string) ?? "" },
    tokenHash: link.link.token_hash,
    onlyExpenseId: link.link.expense_id,
  };
}

/** Refuses a bill-scoped caller's write that names anything but its own bill. Null when allowed. */
async function outsideBillScope(
  sb: SupabaseClient,
  ctx: InviteContext,
  body: { expenseId?: string | null; editId?: string; settlementId?: string },
): Promise<Response | null> {
  const only = ctx.onlyExpenseId;
  if (!only) return null;
  if (body.expenseId != null) return body.expenseId === only ? null : err("FORBIDDEN", 403, "this link is for one bill");
  if (body.editId) {
    const { data } = await sb.from("web_expense_edits").select("expense_id").eq("id", body.editId).maybeSingle();
    return data?.expense_id === only ? null : err("FORBIDDEN", 403, "this link is for one bill");
  }
  // A payment screenshot is checked against the two people in the payment by its own action.
  if (body.settlementId) return null;
  return err("FORBIDDEN", 403, "this link is for one bill");
}

async function resolveInvite(sb: SupabaseClient, token: unknown): Promise<InviteContext | Response> {
  if (typeof token !== "string" || !INVITE_TOKEN_SHAPE.test(token)) return err("GONE", 404, "unknown invite");
  const { data: group } = await sb
    .from("groups").select("id, name, emoji")
    .eq("invite_token", token).is("deleted_at", null)
    .maybeSingle();
  if (!group) return err("GONE", 404, "unknown invite");
  return { group: group as InviteContext["group"], tokenHash: await sha256Hex(`invite:${token}`) };
}

const INVITE_HEADER_NAMES = 4;

/** What the landing shows before asking for anything: who is already in the group. First names only. */
async function buildInviteHeader(sb: SupabaseClient, group: InviteContext["group"]) {
  const { data: members } = await sb
    .from("members").select("user_id, joined_at")
    .eq("group_id", group.id).eq("status", "ACTIVE")
    .order("joined_at", { ascending: true });
  const ids = (members ?? []).map((m) => m.user_id as string);
  let names: string[] = [];
  if (ids.length > 0) {
    const { data: users } = await sb.from("users").select("id, display_name").in("id", ids.slice(0, INVITE_HEADER_NAMES));
    const byId = new Map((users ?? []).map((u) => [u.id as string, (u.display_name as string) ?? ""]));
    names = ids.slice(0, INVITE_HEADER_NAMES)
      .map((id) => (byId.get(id) ?? "").trim().split(/\s+/)[0])
      .filter((n) => n.length > 0);
  }
  return { groupName: group.name, emoji: group.emoji, memberCount: ids.length, memberNames: names };
}

/** POST /web-claim/invite-resolve — `{ token, sessionToken? }`. Same states as the bill `resolve`. */
async function actionInviteResolve(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string },
  req: Request,
): Promise<Response> {
  const principal = callerIp(req);
  if (await isRateLimited(sb, "invite-resolve", principal)) return err("EXPIRED", 410, "rate limited");
  await recordSubmission(sb, "invite-resolve", principal);

  const ctx = await resolveInvite(sb, body.token);
  if (ctx instanceof Response) return ctx;
  const header = await buildInviteHeader(sb, ctx.group);

  const session = await resolveSession(sb, ctx.group.id, body.sessionToken);
  if (session) {
    if (session.claimedElsewhere) return json({ state: "claimed_elsewhere", header });
    const { data: user } = await sb.from("users").select("id, display_name").eq("id", session.user_id).maybeSingle();
    return json({ state: "welcome_back", header, identity: { userId: user?.id, name: user?.display_name } });
  }

  const candidates = await pickableNames(sb, ctx.group.id);
  if (candidates.length === 0) return json({ state: "name_entry", header });
  return json({ state: "pick_name", header, candidates });
}

/** POST /web-claim/invite-name — `{ token, name, force? }`. The bill `name` action, minus the bill. */
async function actionInviteName(
  sb: SupabaseClient,
  body: { token?: string; name?: string; force?: boolean },
): Promise<Response> {
  const ctx = await resolveInvite(sb, body.token);
  if (ctx instanceof Response) return ctx;
  const groupId = ctx.group.id;
  return withTokenWriteGuard(sb, ctx.tokenHash, `group ${groupId}`, async () => {
    const name = normalizeName(body.name ?? "");
    if (!name) return err("BAD_REQUEST", 400, "name required");

    const { data: activeMembers } = await sb.from("members").select("user_id").eq("group_id", groupId).eq("status", "ACTIVE");
    const memberIds = (activeMembers ?? []).map((m) => m.user_id as string);
    const { data: memberUsers } = memberIds.length
      ? await sb.from("users").select("id, display_name, is_placeholder").in("id", memberIds)
      : { data: [] as Array<{ id: string; display_name: string; is_placeholder: boolean }> };

    const exact = (memberUsers ?? []).find((u) => namesExactlyMatch(u.display_name as string, name));
    if (exact) {
      const suffixes: string[] = [];
      for (let n = 2; suffixes.length < 3 && n < 10; n++) {
        const candidate = `${name} ${n}`;
        if (!(memberUsers ?? []).some((u) => namesExactlyMatch(u.display_name as string, candidate))) suffixes.push(candidate);
      }
      return json({ blocked: true, suggestions: suffixes });
    }

    if (!body.force) {
      const fuzzy = (memberUsers ?? []).find((u) => namesFuzzyMatch(u.display_name as string, name));
      if (fuzzy) {
        const evidence = await withEvidence(sb, groupId, { id: fuzzy.id as string, display_name: fuzzy.display_name as string });
        return json({ suggestion: evidence });
      }
    }

    const { count: placeholderCount } = await sb
      .from("users").select("id", { count: "exact", head: true })
      .eq("placeholder_group_id", groupId).eq("is_placeholder", true);
    if ((placeholderCount ?? 0) >= MAX_PLACEHOLDERS_PER_GROUP) return err("EXPIRED", 410, "too many placeholders");

    const now = Date.now();
    const userId = newId();
    const sessionToken = newPlaintextToken();
    const { data: created, error: createErr } = await sb.rpc("create_web_placeholder", {
      p_group_id: groupId,
      p_expense_id: null,
      p_name: name,
      p_user_id: userId,
      p_member_id: newId(),
      p_session_id: newId(),
      p_session_token_hash: await sha256Hex(sessionToken),
      p_participant_id: null,
      p_now: now,
    });
    if (createErr) return err("BACKEND", 500, createErr.message);
    if (!created.created) return json({ blocked: true, suggestions: [`${name} 2`, `${name} 3`, `${name} 4`] });

    return json({ created: true, userId, name: created.name, sessionToken });
  });
}

/** POST /web-claim/invite-claim — `{ token, placeholderUserId }`. "That's me" on the invite page. */
async function actionInviteClaim(
  sb: SupabaseClient,
  body: { token?: string; placeholderUserId?: string },
): Promise<Response> {
  const ctx = await resolveInvite(sb, body.token);
  if (ctx instanceof Response) return ctx;
  return withTokenWriteGuard(sb, ctx.tokenHash, `group ${ctx.group.id}`, async () => {
    if (!body.placeholderUserId) return err("BAD_REQUEST", 400, "placeholderUserId required");
    const sessionToken = newPlaintextToken();
    const { data, error } = await sb.rpc("claim_web_placeholder", {
      p_group_id: ctx.group.id,
      p_placeholder_user_id: body.placeholderUserId,
      p_session_id: newId(),
      p_session_token_hash: await sha256Hex(sessionToken),
      p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    if (!data.won) return json({ won: false });
    const { data: user } = await sb.from("users").select("display_name").eq("id", body.placeholderUserId).maybeSingle();
    return json({ won: true, sessionToken, userId: body.placeholderUserId, name: user?.display_name });
  });
}

// ── Paying back, and fixing what you recorded (one-time-splits Part B, B4) ──────────────────────
// A guest's payments on THIS bill only, recorded and corrected through `record_web_payment` /
// `edit_web_payment`, which re-check everything under a row lock. The session decides who the guest
// is; nothing in the body can name another payer. The person owed corrects a payment from the app.

/** What the session's person has paid back on this bill, and what they still owe on it. */
async function myPaymentsOnBill(sb: SupabaseClient, expenseId: string, userId: string) {
  const { data, error } = await sb.rpc("web_bill_payments", {
    p_expense_id: expenseId, p_user_id: userId,
  });
  // Never let an older summary interpret a missing row or failed read as a paid bill.
  if (error || !data) throw new Error("Payment balance unavailable");
  return data;

}

/** POST /web-claim/payments — the guest's own payments on this bill. A read, so no write guard. */
async function actionPayments(sb: SupabaseClient, body: { token?: string; sessionToken?: string }): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  const session = await resolveSession(sb, ctx.link.group_id, body.sessionToken);
  if (!session) return err("SESSION_REQUIRED", 401);
  return json(await myPaymentsOnBill(sb, ctx.link.expense_id, session.user_id));
}

/** POST /web-claim/pay-once — "I paid {payer}" for some or all of the guest's share of this bill. */
async function actionPay(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; amountSubunits?: number; app?: string | null;
    requestId?: string; payerUserId?: string; currency?: string;
  },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!Number.isSafeInteger(body.amountSubunits) || typeof body.requestId !== "string" ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(body.requestId) ||
        !body.payerUserId || !body.currency) {
      return err("BAD_REQUEST", 409, "Reload the bill before recording a payment.");
    }
    // The request ledger outlives voids and corrections. On first use the allocator locks
    // the expense and checks the displayed recipient and currency against its current split.
    const { data, error } = await sb.rpc("record_web_group_payment_once", {
      p_group_id: ctx.link.group_id, p_expense_id: ctx.link.expense_id,
      p_actor: session.user_id, p_from: session.user_id,
      p_to: body.payerUserId, p_currency: body.currency, p_request_id: body.requestId,
      p_amount: body.amountSubunits, p_payment_app: body.app ?? null, p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    return json({ ok: data.ok, reason: data.reason ?? null, ceilingSubunits: data.ceiling ?? null,
      ...(await myPaymentsOnBill(sb, ctx.link.expense_id, session.user_id)) });
  });
}

/** POST /web-claim/payment — change (or, with 0, remove) the guest's OWN payment on this bill. The
 *  same browser keeps the session, which is what "remembers her" means (mockup 11). */
async function actionPaymentEdit(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; settlementId?: string; amountSubunits?: number },
): Promise<Response> {
  const ctx = await resolveLink(sb, body.token);
  if (ctx instanceof Response) return ctx;
  if (!compatibleScale(body, ctx.expense.currency)) return refreshForMoney();
  return withWriteGuard(sb, ctx, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.link.group_id, body.sessionToken));
    if (session instanceof Response) return session;
    if (!body.settlementId || !Number.isInteger(body.amountSubunits)) {
      return err("BAD_REQUEST", 400, "settlementId and amountSubunits required");
    }
    const { data, error } = await sb.rpc("edit_web_payment", {
      p_expense_id: ctx.link.expense_id,
      p_settlement_id: body.settlementId,
      p_actor: session.user_id,
      p_new_amount: body.amountSubunits,
      p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    if (data.reason === "NOT_YOURS") return err("FORBIDDEN", 403, "only the person who paid can change this here");
    return json({ ok: data.ok, reason: data.reason ?? null, ceilingSubunits: data.ceiling ?? null,
      ...(await myPaymentsOnBill(sb, ctx.link.expense_id, session.user_id)) });
  });
}

// ── The web group page (docs/features/web-group-page.md) ─────────────────────────────────────────
// The `/j/` page, after "who are you?", is the whole group: every expense, what you owe, paying people
// back, fixing an expense and adding one. Every action here takes the GROUP invite token plus the guest's
// session, re-resolves both from scratch, and passes only the session's own user id to the database as
// the actor. Money writes go through service-role RPCs that re-check membership and the causal
// split_version under a row lock; nothing in a body can name who the guest is.

interface GroupGuest {
  ctx: InviteContext;
  session: Session;
}

/** Invite token + session → the guest, or the Response to send. Reads allow a claimed-elsewhere session
 *  (the page then shows "open the app"); writes go through [requireGroupWriter]. */
async function resolveGroupGuest(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string },
): Promise<GroupGuest | Response> {
  const ctx = await resolveGroupScope(sb, body.token);
  if (ctx instanceof Response) return ctx;
  const session = await resolveSession(sb, ctx.group.id, body.sessionToken);
  if (!session) return err("SESSION_REQUIRED", 401);
  return { ctx, session };
}

async function withGroupWriter(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; expenseId?: string | null; editId?: string; settlementId?: string },
  action: (g: GroupGuest) => Promise<Response>,
): Promise<Response> {
  const ctx = await resolveGroupScope(sb, body.token);
  if (ctx instanceof Response) return ctx;
  const outside = await outsideBillScope(sb, ctx, body);
  if (outside) return outside;
  return withTokenWriteGuard(sb, ctx.tokenHash, `group ${ctx.group.id}`, async () => {
    const session = requireWritableSession(await resolveSession(sb, ctx.group.id, body.sessionToken));
    if (session instanceof Response) return session;
    return action({ ctx, session });
  });
}

/** The live bill-link token for each itemized bill the guest is on, minting one where none exists, so
 *  "Waiting on you" can open the existing claim page. Same token shape and hash as the app's
 *  `create_web_bill_link`, so either side's token resolves everywhere. */
async function billTokensFor(sb: SupabaseClient, groupId: string, expenseIds: string[], actor: string) {
  const out: Record<string, string> = {};
  if (expenseIds.length === 0) return out;
  const { data: links } = await sb.from("web_bill_links")
    .select("expense_id, token").in("expense_id", expenseIds).is("revoked_at", null).not("token", "is", null);
  for (const l of links ?? []) out[l.expense_id as string] ??= l.token as string;
  const now = Date.now();
  for (const id of expenseIds) {
    if (out[id]) continue;
    const token = newPlaintextToken();
    const { error } = await sb.from("web_bill_links").insert({
      id: newId(), expense_id: id, group_id: groupId, token_hash: await sha256Hex(token), token,
      created_by: actor, created_at: now, expires_at: null, updated_at: now,
    });
    if (!error) out[id] = token;
  }
  return out;
}

/** POST /web-claim/group-view — `{ token, sessionToken }`. The whole group, from the guest's seat. */
async function actionGroupView(sb: SupabaseClient, body: { token?: string; sessionToken?: string }): Promise<Response> {
  const guest = await resolveGroupGuest(sb, body);
  if (guest instanceof Response) return guest;
  const { ctx, session } = guest;
  // Before the snapshot, for the same reason as buildBill's.
  const version = await activityVersion(sb, ctx.group.id);
  const { data: snap, error } = await sb.rpc("web_group_snapshot", { p_group_id: ctx.group.id, p_user_id: session.user_id });
  if (error) return err("BACKEND", 500, error.message);
  const { data: g } = await sb.from("groups").select("base_currency").eq("id", ctx.group.id).maybeSingle();
  const me = (snap.members as Array<{ userId: string; name: string }>).find((m) => m.userId === session.user_id);
  // Scenario 4: only bills that list the guest as there get a claim link. Steve never sees Joe's dinner
  // as something to claim, though it is in the list like every other expense.
  const mine = (snap.expenses as Array<{ id: string; splitMode: string; participantIds: string[] }>)
    .filter((e) => e.splitMode === "ITEMIZED" && e.participantIds.includes(session.user_id))
    .map((e) => e.id);
  const billTokens = session.claimedElsewhere ? {} : await billTokensFor(sb, ctx.group.id, mine, session.user_id);
  const view = { ...snap };
  const only = ctx.onlyExpenseId;
  if (only) {
    // A bill link sees its own bill, the payments that landed on it and its change log, nothing else.
    view.expenses = (snap.expenses as Array<{ id: string }>).filter((e) => e.id === only);
    view.payments = ((snap.payments ?? []) as Array<{ applied?: Array<{ expenseId: string; subunits: number }> }>)
      .filter((p) => (p.applied ?? []).some((a) => a.expenseId === only))
      .map((p) => ({ ...p, applied: (p.applied ?? []).filter((a) => a.expenseId === only) }));
    view.edits = ((snap.edits ?? []) as Array<{ expenseId: string }>).filter((x) => x.expenseId === only);
    view.extras = [];
  }
  if (view.expenses.some((e: { currency: string }) => !compatibleScale(body, e.currency))) return refreshForMoney();
  return json({
    header: { groupName: ctx.group.name, emoji: ctx.group.emoji, baseCurrency: g?.base_currency ?? "USD" },
    me: { userId: session.user_id, name: me?.name ?? "You" },
    readOnly: session.claimedElsewhere,
    billTokens: only ? {} : billTokens,
    onlyExpenseId: only ?? null,
    ...view,
    version,
  });
}

/** Most places one `home` call reads: a guest's browser rarely knows more than a handful. */
const HOME_MAX_ENTRIES = 20;

interface HomeAmount {
  currency: string;
  subunits: number;
}

/** Adds [subunits] to [currency]'s total in [into]. */
function addAmount(into: HomeAmount[], currency: string, subunits: number) {
  const row = into.find((a) => a.currency === currency);
  if (row) row.subunits += subunits;
  else into.push({ currency, subunits });
}

/**
 * POST /web-claim/home — `{ entries: [{ token, sessionToken }] }`. The web home page (`/j/` under a
 * returning guest's group, `design/web-home-mockup.html`): for each link this browser holds a session on,
 * the group's name and emoji, its people count and the guest's live balances, in one call.
 *
 * Each entry is authorised on its own, exactly as `group-view` would be (the link must be live and the
 * session must belong to that link's group), and a bill link stays confined to its one bill. A failure is
 * per entry, never the whole answer: `gone` (revoked link, deleted group or bill) or `session` (released
 * or removed), so the page can explain or drop that one row.
 *
 * Each person counts once per currency, at the difference (`netByPair` in `web/src/lib/money/balances.ts`,
 * D-02), so these totals match the group page's Balances tab.
 */
async function actionHome(sb: SupabaseClient, body: { entries?: Array<{ token?: string; sessionToken?: string }> }): Promise<Response> {
  const entries = Array.isArray(body.entries) ? body.entries.slice(0, HOME_MAX_ENTRIES) : [];
  const results = await Promise.all(entries.map(async (entry) => {
    const token = typeof entry?.token === "string" ? entry.token : "";
    try {
      const ctx = await resolveGroupScope(sb, token);
      if (ctx instanceof Response) return { token, ok: false, reason: "gone" };
      const session = await resolveSession(sb, ctx.group.id, entry.sessionToken);
      if (!session) return { token, ok: false, reason: "session" };
      const version = await activityVersion(sb, ctx.group.id);
      const { data: snap, error } = await sb.rpc("web_group_snapshot", { p_group_id: ctx.group.id, p_user_id: session.user_id });
      if (error) throw new Error(error.message);
      const { data: g } = await sb.from("groups").select("kind").eq("id", ctx.group.id).maybeSingle();
      type SnapExpense = {
        id: string; title: string; currency: string; payerUserId: string | null;
        shares: Array<{ userId: string; remainingSubunits: number }>;
      };
      const members = (snap.members ?? []) as Array<{ userId: string; name: string }>;
      let expenses = (snap.expenses ?? []) as SnapExpense[];
      const only = ctx.onlyExpenseId;
      if (only) expenses = expenses.filter((e) => e.id === only);
      if (expenses.some((e) => !compatibleScale(body, e.currency))) return { token, ok: false, reason: "reload" };
      const me = session.user_id;
      const iOwe: HomeAmount[] = [];
      const owedToMe: HomeAmount[] = [];
      const net = new Map<string, HomeAmount>();
      const addNet = (other: string, currency: string, subunits: number) => {
        const key = JSON.stringify([other, currency]);
        net.set(key, { currency, subunits: (net.get(key)?.subunits ?? 0) + subunits });
      };
      for (const e of expenses) {
        if (!e.payerUserId) continue;
        for (const share of e.shares ?? []) {
          if (share.userId === e.payerUserId || share.remainingSubunits <= 0) continue;
          if (share.userId === me) addNet(e.payerUserId, e.currency, -share.remainingSubunits);
          else if (e.payerUserId === me) addNet(share.userId, e.currency, share.remainingSubunits);
        }
      }
      // Money paid ahead is owed back until a bill uses it. A bill link shows its own bill and nothing else.
      type SnapExtra = { fromUserId: string; toUserId: string; currency: string; leftSubunits: number };
      for (const x of only ? [] : (snap.extras ?? []) as SnapExtra[]) {
        if (x.fromUserId === me) addNet(x.toUserId, x.currency, x.leftSubunits);
        else if (x.toUserId === me) addNet(x.fromUserId, x.currency, -x.leftSubunits);
      }
      for (const { currency, subunits } of net.values()) {
        if (subunits < 0) addAmount(iOwe, currency, -subunits);
        else if (subunits > 0) addAmount(owedToMe, currency, subunits);
      }
      const bill = only ? expenses[0] : undefined;
      return {
        token,
        ok: true,
        groupId: ctx.group.id,
        kind: only ? "bill" : "group",
        quick: g?.kind === "quick",
        groupName: ctx.group.name,
        emoji: ctx.group.emoji,
        memberCount: members.length,
        expenseCount: expenses.length,
        billTitle: bill?.title ?? null,
        payerName: bill?.payerUserId ? (members.find((m) => m.userId === bill.payerUserId)?.name ?? null) : null,
        iOwe,
        owedToMe,
        version,
      };
    } catch (e) {
      console.error(`web-claim home: ${(e as Error).message}`);
      return { token, ok: false, reason: "error" };
    }
  }));
  return json({ entries: results });
}

/** POST /web-claim/group-pay — `{ token, sessionToken, toUserId | fromUserId, currency, amountSubunits, app?, expenseId? }`.
 *  `toUserId` is "I paid them"; `fromUserId` is "they paid me", recorded by the person paid (a partial
 *  payment on a bill the guest paid for). Exactly one, and the guest is always one side: a guest never
 *  records a payment between two other people. With `expenseId` the payment pays down that one bill only.
 *  With `net: true` the amount is cash on the pair's difference and the smaller side cancels in full; that
 *  needs a `requestId`. Without either (pages loaded before netting), it pays one direction, oldest first. */
async function actionGroupPay(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; toUserId?: string; fromUserId?: string; currency?: string;
    amountSubunits?: number; app?: string | null; expenseId?: string | null; requestId?: string; net?: boolean;
  },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    if (!compatibleScale(body, body.currency)) return refreshForMoney();
    if (!body.toUserId === !body.fromUserId || !body.currency || !Number.isInteger(body.amountSubunits)) {
      return err("BAD_REQUEST", 400, "one of toUserId or fromUserId, plus currency and amountSubunits, required");
    }
    if (body.requestId != null && (typeof body.requestId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(body.requestId))) {
      return err("BAD_REQUEST", 400, "invalid payment request ID");
    }
    const from = body.fromUserId ?? session.user_id;
    const to = body.toUserId ?? session.user_id;
    if (body.net && (!body.requestId || body.expenseId != null)) {
      return err("BAD_REQUEST", 400, "a net payment needs a requestId and no expenseId");
    }
    const payment = {
      p_group_id: ctx.group.id, p_from: from, p_to: to, p_currency: body.currency,
      p_amount: body.amountSubunits, p_payment_app: body.app ?? null, p_now: Date.now(), p_actor: session.user_id,
    };
    const { data, error } = body.net
      ? await sb.rpc("record_web_net_payment_once", { ...payment, p_request_id: body.requestId })
      : await sb.rpc(body.requestId ? "record_web_group_payment_once" : "record_web_group_payment", {
        ...payment, p_expense_id: body.expenseId ?? null,
        ...(body.requestId ? { p_request_id: body.requestId } : {}),
      });
    if (error) return err("BACKEND", 500, error.message);
    return json({
      ok: data.ok, reason: data.reason ?? null, detail: data.detail ?? null, ceilingSubunits: data.ceiling ?? null,
      settlementId: data.settlement_id ?? null,
    });
  });
}

const MAX_COMMENT_CHARS = 2000;

/** POST /web-claim/group-comment — `{ token, sessionToken, expenseId, body }`. A guest's comment on one
 *  expense, written as the guest (`comments.user_id` = the placeholder), exactly the row the app writes. */
async function actionGroupComment(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; expenseId?: string; body?: string },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    const text = (body.body ?? "").trim();
    if (!body.expenseId || !text) return err("BAD_REQUEST", 400, "expenseId and body required");
    if (text.length > MAX_COMMENT_CHARS) return err("BAD_REQUEST", 400, "comment too long");
    const { data: e } = await sb.from("expenses").select("id").eq("id", body.expenseId).eq("group_id", ctx.group.id)
      .is("deleted_at", null).maybeSingle();
    if (!e) return err("NOT_FOUND", 404, "no such expense in this group");
    const now = Date.now();
    const id = newId();
    const { error } = await sb.from("comments").insert({
      id, expense_id: body.expenseId, group_id: ctx.group.id, user_id: session.user_id, body: text,
      created_at: now, updated_at: now,
    });
    if (error) return err("BACKEND", 500, error.message);
    return json({ ok: true, commentId: id });
  });
}

/** Same bucket and path shape as the app's uploads (`ReceiptUploadManager`): the receipts bucket's
 *  policies and the group purge's prefix delete already cover `<group>/payments/...`. */
const PROOF_BUCKET = "receipts";
const MAX_PROOF_BYTES = 6 * 1024 * 1024;
const PROOF_TYPES: Record<string, string> = { "image/jpeg": "jpg", "image/png": "png", "image/webp": "webp" };

/** POST /web-claim/group-payment-proof — `{ token, sessionToken, settlementId, file?: { data, mimeType } }`.
 *  Attaches (or, with no `file`, removes) the screenshot on a payment the guest is one of the two people
 *  in. One live proof per payment chain: a new one soft-deletes the old row, like the app. */
async function actionGroupPaymentProof(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; settlementId?: string; file?: { data?: string; mimeType?: string } | null },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    if (!body.settlementId) return err("BAD_REQUEST", 400, "settlementId required");
    const { data: st } = await sb.from("settlements")
      .select("id, from_user_id, to_user_id, original_settlement_id")
      .eq("id", body.settlementId).eq("group_id", ctx.group.id).is("deleted_at", null).maybeSingle();
    if (!st) return err("NOT_FOUND", 404, "no such payment");
    if (st.from_user_id !== session.user_id && st.to_user_id !== session.user_id) {
      return err("FORBIDDEN", 403, "only the two people in a payment can add proof to it");
    }
    const chainId = (st.original_settlement_id as string | null) ?? (st.id as string);
    const now = Date.now();

    let bytes: Uint8Array | null = null;
    let ext = "";
    if (body.file) {
      ext = PROOF_TYPES[body.file.mimeType ?? ""] ?? "";
      if (!ext || !body.file.data) return err("BAD_REQUEST", 400, "a JPEG, PNG or WebP image is required");
      // 4 base64 chars per 3 bytes: refuse before decoding so a huge body costs nothing.
      if (body.file.data.length > Math.ceil(MAX_PROOF_BYTES / 3) * 4) return err("BAD_REQUEST", 400, "image too large");
      try {
        bytes = Uint8Array.from(atob(body.file.data), (c) => c.charCodeAt(0));
      } catch {
        return err("BAD_REQUEST", 400, "image is not base64");
      }
    }

    const { data: live } = await sb.from("payment_proofs").select("id, storage_path")
      .eq("settlement_id", chainId).is("deleted_at", null);
    let proof: { id: string; url: string } | null = null;
    if (bytes) {
      const id = newId();
      const path = `${ctx.group.id}/payments/${chainId}/${id}.${ext}`;
      const up = await sb.storage.from(PROOF_BUCKET).upload(path, bytes, { contentType: body.file!.mimeType, upsert: true });
      if (up.error) return err("BACKEND", 500, up.error.message);
      const url = `${Deno.env.get("SUPABASE_URL")}/storage/v1/object/public/${PROOF_BUCKET}/${path}`;
      const { error } = await sb.from("payment_proofs").insert({
        id, settlement_id: chainId, group_id: ctx.group.id, uploaded_by: session.user_id, storage_path: path, url,
        mime_type: body.file!.mimeType, size_bytes: bytes.length, created_at: now, updated_at: now,
      });
      if (error) return err("BACKEND", 500, error.message);
      proof = { id, url };
    }
    // Retire the old screenshot only once the new one is safely in, so a failed upload never leaves the
    // payment with none. Soft delete: the tombstone has to reach every phone (data/AGENTS.md Rule 1).
    const old = (live ?? []).map((r) => r.id as string);
    if (old.length > 0) {
      const { error } = await sb.from("payment_proofs").update({ deleted_at: now, updated_at: now })
        .in("id", old);
      if (error) return err("BACKEND", 500, error.message);
      // Best effort, per object (never a prefix): the same cleanup `ActivityRepositoryImpl.deleteReceipt` does.
      await sb.storage.from(PROOF_BUCKET).remove((live ?? []).map((r) => r.storage_path as string));
    }
    return json({ ok: true, proof });
  });
}

const SCAN_MEDIA_TYPES = new Set(["image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "application/pdf"]);
const MAX_SCAN_PAGES = 4;
/** Base64 characters across all pages: about 9 MB of image, well above a downscaled phone photo. */
const MAX_SCAN_BASE64 = 12_000_000;

/** POST /web-claim/group-receipt-scan — `{ token, sessionToken, files: [{ data, mediaType }], mode? }`.
 *  The web group page's "Scan a receipt", for both kinds of expense: `mode: "summary"` reads the total for
 *  an even or exact split, no mode reads the lines for an itemized one. This only proves who the guest is;
 *  `extract-receipt` does the paid work and owns the guest scan limits, under the service role. */
async function actionGroupReceiptScan(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; files?: Array<{ data?: unknown; mediaType?: unknown }>; mode?: unknown },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    const files = Array.isArray(body.files) ? body.files : [];
    if (files.length === 0 || files.length > MAX_SCAN_PAGES) return err("BAD_REQUEST", 400, "1 to 4 pages");
    let size = 0;
    for (const f of files) {
      if (typeof f.data !== "string" || typeof f.mediaType !== "string" || !SCAN_MEDIA_TYPES.has(f.mediaType)) {
        return err("BAD_REQUEST", 400, "each page needs data and an image or PDF mediaType");
      }
      size += f.data.length;
    }
    if (size > MAX_SCAN_BASE64) return err("BAD_REQUEST", 400, "receipt too large");
    const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
    const res = await fetch(`${Deno.env.get("SUPABASE_URL")}/functions/v1/extract-receipt`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${key}`, apikey: key },
      body: JSON.stringify({
        files: files.map((f) => ({ data: f.data, mediaType: f.mediaType })),
        groupId: ctx.group.id,
        mode: body.mode === "summary" ? "summary" : undefined,
        webGuest: { sessionId: session.id, userId: session.user_id },
      }),
    });
    const out = await res.json().catch(() => ({ error: "scan failed" }));
    return json(out, res.status);
  });
}

const SPLIT_MODES = new Set(["EVEN", "EXACT", "PERCENT", "ITEMIZED"]);
const MAX_NEW_NAMES = 10;

interface PersonIn { userId?: string; newName?: string; exactSubunits?: number; percent?: number }

/** Validate names at the edge; the SQL write creates them in the expense transaction. */
function expensePeople(people: PersonIn[]): Array<Record<string, string | number>> | Response {
  if (people.filter((p) => p?.newName).length > MAX_NEW_NAMES) return err("BAD_REQUEST", 400, "too many new names");
  const out: Array<Record<string, string | number>> = [];
  for (const person of people) {
    if (!person) return err("BAD_REQUEST", 400, "person required");
    const name = typeof person.newName === "string" ? normalizeName(person.newName) : "";
    if (!person.userId && !name) return err("BAD_REQUEST", 400, "person needs userId or newName");
    const identity: Record<string, string | number> = person.userId ? { user_id: person.userId } : { new_name: name };
    if (person.percent !== undefined && (typeof person.percent !== "number" || !Number.isFinite(person.percent))) {
      return err("BAD_REQUEST", 400, "percent must be a number");
    }
    const withExact = person.exactSubunits === undefined ? identity : { ...identity, exact: person.exactSubunits };
    out.push(person.percent === undefined ? withExact : { ...withExact, percent: person.percent });
  }
  return out;
}

/** A refused money write raises inside the RPC with a "web expense: …" message the page can show. A 200
 *  with `ok: false`, like `pay`'s ceiling refusal: the guest typed something, and the page has to say what. */
function rpcRefusal(error: { message: string }): Response {
  const m = /web expense: (.*)$/.exec(error.message);
  return m ? json({ ok: false, reason: "INVALID", detail: m[1] }) : err("BACKEND", 500, error.message);
}

/** POST /web-claim/group-expense-create — a guest adds an expense. Body: `{ token, sessionToken, title,
 *  amountSubunits, currency, date, payerUserId, splitMode: EVEN|EXACT|PERCENT|ITEMIZED, people: PersonIn[],
 *  items?: [{ label, quantity, lineTotalSubunits }], categoryId? }`. */
async function actionGroupExpenseCreate(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; title?: string; amountSubunits?: number; currency?: string; date?: string;
    payerUserId?: string; splitMode?: string; people?: PersonIn[]; requestId?: string;
    items?: Array<{ label?: string; quantity?: number; lineTotalSubunits?: number }>; categoryId?: string | null;
    /** Itemized only, from a scanned receipt: subunits, each split proportionally like an app-made bill. */
    extras?: { tax?: number; tip?: number; gratuity?: number; discount?: number; other?: number } | null;
  },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    if (!compatibleScale(body, body.currency)) return refreshForMoney();
    if (!body.splitMode || !SPLIT_MODES.has(body.splitMode) || !Array.isArray(body.people)) {
      return err("BAD_REQUEST", 400, "splitMode and people required");
    }
    const people = expensePeople(body.people);
    if (people instanceof Response) return people;
    if (body.requestId != null && (typeof body.requestId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(body.requestId))) {
      return err("BAD_REQUEST", 400, "invalid expense request ID");
    }
    const expenseId = body.requestId ?? newId();
    const { data, error } = await sb.rpc("write_web_expense_with_people", { p_create: true, p_write: {
      p_group_id: ctx.group.id,
      p_actor: session.user_id,
      p_expense_id: expenseId,
      p_title: body.title ?? "",
      p_amount: body.amountSubunits ?? 0,
      p_currency: body.currency ?? "",
      p_date: body.date ?? "",
      p_payer: body.payerUserId ?? session.user_id,
      p_split_mode: body.splitMode,
      p_people: people,
      p_items: (body.items ?? []).map((i) => ({ label: i.label ?? "", quantity: i.quantity ?? 0, line_total: i.lineTotalSubunits ?? -1 })),
      p_category_id: body.categoryId ?? null,
      p_now: Date.now(),
      p_extras: body.splitMode === "ITEMIZED" && body.extras ? body.extras : null,
    } });
    if (error) return rpcRefusal(error);
    if (!data.ok) return json({ ok: false, reason: data.reason, detail: data.detail ?? null });
    let billToken: string | null = null;
    if (body.splitMode === "ITEMIZED") {
      billToken = (await billTokensFor(sb, ctx.group.id, [expenseId], session.user_id))[expenseId] ?? null;
    }
    return json({ ok: true, expenseId: data.expense_id, billToken });
  });
}

/** POST /web-claim/group-expense-edit — `{ token, sessionToken, expenseId, baseSplitVersion, title?,
 *  amountSubunits?, payerUserId?, splitMode?, people?, date?, categoryId?, taxSubunits?, tipSubunits? }`.
 *  Applies at once; STALE means someone changed the money since the page read it, and the page reloads and
 *  shows the newer numbers. PAYMENTS (nothing written) lists what people already paid the old payer; the same
 *  request with every listed id in `voidPaymentIds` removes them with the change. Tax and tip apply to itemized bills only (the RPC refuses them elsewhere). */
async function actionGroupExpenseEdit(
  sb: SupabaseClient,
  body: {
    token?: string; sessionToken?: string; expenseId?: string; baseSplitVersion?: number; title?: string;
    amountSubunits?: number; payerUserId?: string; splitMode?: string; people?: PersonIn[];
    date?: string; categoryId?: string; taxSubunits?: number; tipSubunits?: number; voidPaymentIds?: unknown;
  },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    if (!body.expenseId) return err("BAD_REQUEST", 400, "expenseId required");
    if (!("ledgerScale" in body) || body.ledgerScale !== 2) {
      const { data, error } = await sb.from("expenses").select("currency")
        .eq("group_id", ctx.group.id).eq("id", body.expenseId).maybeSingle();
      if (error) return err("BACKEND", 500, error.message);
      if (!compatibleScale(body, data?.currency)) return refreshForMoney();
    }
    const more: Record<string, string | number | string[]> = {};
    if (typeof body.date === "string") more.date = body.date;
    if (typeof body.categoryId === "string") more.category = body.categoryId;
    if (Number.isInteger(body.taxSubunits)) more.tax = body.taxSubunits as number;
    if (Number.isInteger(body.tipSubunits)) more.tip = body.tipSubunits as number;
    if (Array.isArray(body.voidPaymentIds)) {
      more.void_payment_ids = body.voidPaymentIds.filter((id): id is string => typeof id === "string").slice(0, 500);
    }
    let people: Array<Record<string, string | number>> | null = null;
    if (Array.isArray(body.people)) {
      const resolved = expensePeople(body.people);
      if (resolved instanceof Response) return resolved;
      people = resolved;
    }
    const { data, error } = await sb.rpc("edit_web_expense_checked", { p_write: {
      p_expense_id: body.expenseId,
      p_group_id: ctx.group.id,
      p_actor: session.user_id,
      p_base_split_version: body.baseSplitVersion ?? null,
      p_title: body.title ?? null,
      p_amount: Number.isInteger(body.amountSubunits) ? body.amountSubunits : null,
      p_payer: body.payerUserId ?? null,
      p_split_mode: body.splitMode ?? null,
      p_people: people,
      p_now: Date.now(),
      p_more: Object.keys(more).length > 0 ? more : null,
    } });
    if (error) return rpcRefusal(error);
    return json({ ok: data.ok, reason: data.reason ?? null, detail: data.detail ?? null, changed: data.changed ?? false, editId: data.edit_id ?? null, ...(data.payments ? { payments: data.payments } : {}) });
  });
}

/** POST /web-claim/group-expense-undo — `{ token, sessionToken, editId }`. Anyone in the group may undo. */
async function actionGroupExpenseUndo(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; editId?: string },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    if (!body.editId) return err("BAD_REQUEST", 400, "editId required");
    const { data, error } = await sb.rpc("undo_web_expense_edit", {
      p_edit_id: body.editId, p_group_id: ctx.group.id, p_actor: session.user_id, p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    return json({ ok: data.ok, reason: data.reason ?? null, changed: data.changed ?? false });
  });
}

/** POST /web-claim/group-member-add — `{ token, sessionToken, name }`. The members bar's "+ Add": a guest
 *  adds someone by name, the same placeholder an expense's "+ Add" creates. A clash with someone already
 *  in the group is `{ ok: false, reason: "NAME_TAKEN", name }`, so the page can say who it matched. */
async function actionGroupMemberAdd(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; name?: string },
): Promise<Response> {
  return withGroupWriter(sb, body, async ({ ctx, session }) => {
    const name = typeof body.name === "string" ? normalizeName(body.name) : "";
    if (!name) return err("BAD_REQUEST", 400, "name required");
    const { count } = await sb.from("users").select("id", { count: "exact", head: true })
      .eq("placeholder_group_id", ctx.group.id).eq("is_placeholder", true);
    if ((count ?? 0) >= MAX_PLACEHOLDERS_PER_GROUP) {
      return json({ ok: false, reason: "INVALID", detail: "This group has too many added names" });
    }
    const { data, error } = await sb.rpc("add_web_group_name", {
      p_group_id: ctx.group.id, p_name: name, p_user_id: newId(), p_member_id: newId(),
      p_actor: session.user_id, p_now: Date.now(),
    });
    if (error) return err("BACKEND", 500, error.message);
    if (!data.created) return json({ ok: false, reason: "NAME_TAKEN", name: data.name, userId: data.user_id });
    return json({ ok: true, userId: data.user_id, name: data.name });
  });
}

/** POST /web-claim/bill-person-add — `{ token, sessionToken, expenseId?, userId | name }`: puts one more person
 *  on the bill so a serving can name them, since `set_web_item_servings` refuses anyone who is not on it.
 *  `userId` is someone already in the group; `name` adds a new one. Unlike `name` and `claim-placeholder` it
 *  opens no session: the guest is adding a friend, not becoming them. Repeating a call changes nothing. */
async function actionBillPersonAdd(
  sb: SupabaseClient,
  body: { token?: string; sessionToken?: string; expenseId?: unknown; userId?: unknown; name?: unknown },
): Promise<Response> {
  const scope = await resolveBillScope(sb, body, { itemizedOnly: true });
  if (scope instanceof Response) return scope;
  const { group_id: groupId, expense_id: expenseId } = scope.ctx.link;
  return withTokenWriteGuard(sb, scope.tokenHash, `expense ${expenseId}`, async () => {
    const session = requireWritableSession(await resolveSession(sb, groupId, body.sessionToken));
    if (session instanceof Response) return session;
    const now = Date.now();
    let userId = typeof body.userId === "string" ? body.userId : "";
    if (userId) {
      const { data: member, error } = await sb.from("members").select("user_id")
        .eq("group_id", groupId).eq("user_id", userId).eq("status", "ACTIVE")
        .is("placeholder_claim_completed_at", null).maybeSingle();
      if (error) return err("BACKEND", 500, error.message);
      if (!member) return json({ ok: false, reason: "NOT_IN_GROUP" });
    } else {
      const name = typeof body.name === "string" ? normalizeName(body.name) : "";
      if (!name) return err("BAD_REQUEST", 400, "userId or name required");
      const { count } = await sb.from("users").select("id", { count: "exact", head: true })
        .eq("placeholder_group_id", groupId).eq("is_placeholder", true);
      if ((count ?? 0) >= MAX_PLACEHOLDERS_PER_GROUP) return json({ ok: false, reason: "TOO_MANY_NAMES" });
      const { data, error } = await sb.rpc("add_web_group_name", {
        p_group_id: groupId, p_name: name, p_user_id: newId(), p_member_id: newId(),
        p_actor: session.user_id, p_now: now,
      });
      if (error) return err("BACKEND", 500, error.message);
      // Taken: hand back who has it, so the page can offer that person instead of a second one.
      if (!data.created) return json({ ok: false, reason: "NAME_TAKEN", name: data.name, userId: data.user_id });
      userId = data.user_id;
    }
    const participantErr = await ensureParticipant(sb, expenseId, groupId, userId, now);
    if (participantErr) return err("BACKEND", 500, participantErr);
    return json({ ok: true, userId, bill: await buildBill(sb, scope.ctx) });
  });
}

// deno-lint-ignore no-explicit-any
const ACTIONS: Record<string, (sb: SupabaseClient, body: any, req: Request) => Promise<Response>> = {
  resolve: actionResolve,
  name: actionName,
  "claim-placeholder": actionClaimPlaceholder,
  bill: actionBill,
  version: actionVersion,
  claim: actionClaim,
  join: actionJoin,
  share: actionShare,
  servings: actionServings,
  "bill-person-add": actionBillPersonAdd,
  leave: actionLeave,
  edit: actionEdit,
  "add-once": actionEdit,
  undo: actionUndoEdit,
  "bill-edit-once": actionBillEditOnce,
  "add-line-once": actionAddLineOnce,
  payer: actionSetPayer,
  payments: actionPayments,
  pay: actionPay, // An old tab without a replay ID must refresh before writing.
  "pay-once": actionPay,
  payment: actionPaymentEdit,
  done: actionDone,
  release: actionRelease,
  "invite-preview": actionInvitePreview,
  "invite-resolve": actionInviteResolve,
  "invite-name": actionInviteName,
  "invite-claim": actionInviteClaim,
  "group-view": actionGroupView,
  home: actionHome,
  "group-pay": actionGroupPay,
  // Comments are off until further notice, as in the app. Uncomment to accept them from the web again.
  // "group-comment": actionGroupComment,
  "group-payment-proof": actionGroupPaymentProof,
  "group-receipt-scan": actionGroupReceiptScan,
  "group-expense-create": actionGroupExpenseCreate,
  "group-expense-edit": actionGroupExpenseEdit,
  "group-expense-undo": actionGroupExpenseUndo,
  "group-member-add": actionGroupMemberAdd,
};

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS_HEADERS });
  if (req.method !== "POST") return err("METHOD_NOT_ALLOWED", 405);

  const path = new URL(req.url).pathname.replace(/\/+$/, "");
  const action = path.split("/").pop() ?? "";
  const handler = ACTIONS[action];
  if (!handler) return err("NOT_FOUND", 404, `unknown action "${action}"`);

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return err("BAD_REQUEST", 400, "invalid JSON body");
  }

  const sb = serviceClient();
  try {
    return await handler(sb, body, req);
  } catch (e) {
    console.error(`web-claim: unhandled error in "${action}": ${(e as Error).message}`);
    return err("BACKEND", 500);
  }
});
