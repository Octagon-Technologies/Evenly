// Evenly receipt OCR ("Split the bill"). Takes a receipt photo and returns a structured, EDITABLE
// draft of the bill — line items + tax/gratuity/tip/discount — by asking Claude vision for forced
// structured output. The client always lands the user on the editable item list to confirm before any
// money is computed; this function only produces a first draft, never a source of truth.
//
// Inert until configured: set the `ANTHROPIC_API_KEY` secret. Without it the function returns 200 +
// { configured:false } so the client can fall back to manual entry without surfacing an error. A
// 401/403/credit-exhausted response from Anthropic (bad key, revoked key, no funds) routes through
// that same { configured:false } shape, since it's equally unfixable by the client retrying, and
// separately best-effort-alerts `SLACK_ALERT_WEBHOOK_URL` (optional; a no-op if unset) so the owner
// finds out without having to check logs.
//
//   POST multipart/form-data: raw `files` parts, `groupId`, `mode`   // the app's first read, a third smaller
//     or { "files": [{ "data": "<base64>", "mediaType": "image/jpeg" | "application/pdf" }, ...] }  // multi-page
//     or { "imageBase64": "...", "mediaType"?: "image/jpeg" }     // single image inline (legacy)
//     or { "storagePath": "abc.jpg" }                             // object path in the `receipts` bucket
//
// `storagePath` names an OBJECT ONLY. The bucket is always `receipts`, hardcoded — a leading
// `receipts/` is tolerated for older clients and stripped. The caller cannot choose the bucket: this
// download runs with the service role, so a caller-named bucket would read any private bucket.
//
// `files` may mix several photos and/or PDFs — they're read together as ONE bill, so a multi-page
// receipt yields a single item list. PDFs go in as document blocks; images as image blocks.
//
// `groupId` is REQUIRED (400 without it). It scopes the membership check and safe analytics attribution.
// Receipt scans are unlimited; the only pre-model refusal beyond auth/membership is the short per-user
// abuse cooldown below (429).
//
// Auth: send the signed-in user's access token as the Bearer (the client does), with the anon key in the
// `apikey` header. The function REQUIRES a resolvable user (401 otherwise) so the per-user rate limit on
// this paid endpoint actually engages — an anon-key-only caller used to bypass it entirely (P1 #11).
// The one other caller is `web-claim`'s `group-receipt-scan`, for a web group-page guest: it sends the
// service role key and a `webGuest` it has already resolved, and gets tighter guest limits.
//
// ONE primary pass with a single optional escalation (Sonnet 5 -> Opus 5). The primary runs with thinking
// OFF so the whole token budget goes to the tool JSON and the round trip stays short; the escalation runs
// with adaptive thinking for the genuinely hard photos. The escalation is additionally gated by an org-wide
// daily circuit breaker so one bad batch of photos — or a deliberate abuse attempt — can't run up an
// unbounded shared bill. A model can also report `is_receipt: false`, which short-circuits immediately (no
// further paid calls) — this is what stops a selfie, a ride-share summary, or any other non-receipt photo
// from ever reaching the escalation tier, since "is this a receipt at all" is a cheap, reliable
// classification even when full itemized extraction is hard.
//
// This replaced a three-tier Haiku -> Sonnet -> Opus cascade (2026-08-02). Two defects made that cascade
// both slow and wrong:
//   1. The validation gate was strict enough that real receipts almost always failed it, so nearly every
//      scan paid for all three sequential vision calls instead of one. See isValidDraft below.
//   2. Every tier ran with `max_tokens: 2048` and no `thinking` field. On claude-sonnet-5 an omitted
//      `thinking` means ADAPTIVE THINKING AT EFFORT high (a documented change from Sonnet 4.6), and
//      max_tokens caps thinking + tool output TOGETHER — so thinking could eat the budget and the
//      record_receipt JSON got truncated mid-object. A truncated tool_use `input` still parses: the keys
//      that made it through are present and the rest are absent, which the client's `= 0` defaults turn
//      into a bill with item names and 0.00 everywhere. Nothing checked `stop_reason`, so that truncated
//      draft was returned as if it were fine. Both are fixed below: thinking is now explicit, max_tokens
//      has real headroom, and a `max_tokens` stop is treated as a failed pass.
//
// THE MODEL DOES NO ARITHMETIC (2026-08-08). It transcribes the receipt; `billMath.ts` adds it up and
// checks the sum against the PRINTED grand total. Where the two disagree there is no re-read: a subtotal
// filed as a charge is relabeled in code, and any other gap goes straight to the escalation tier. Two defects came from ignoring this — a dollars->cents rescale the model did by truncation, and a
// schema field defined as the sum of its own siblings, which turned the validation gate into a check of
// the model against itself. See contract.ts and billMath.ts.

import { createClient, type SupabaseClient } from "https://esm.sh/@supabase/supabase-js@2";
import {
  EXTRACT_PROMPT,
  type Header,
  headerOf,
  ITEMS_TOOL,
  normalizeReceipt,
  RECEIPT_TOOL,
  type RawReceipt,
  type Receipt,
  withoutLeadingCounts,
} from "./contract.ts";
import {
  type BillMath,
  computeBill,
  fmt,
  relabelDoubleCountedSubtotals,
  relabelIncludedTaxes,
  relabelRepeatedLines,
  sameMoney,
} from "./billMath.ts";
import {
  isUsableSummary,
  normalizeSummary,
  type RawExpenseSummary,
  SUMMARY_PROMPT,
  SUMMARY_TOOL,
} from "./summary.ts";
import { b64encode, type PartLine, readUpload, streamParts } from "./combined.ts";
import { ScanTiming } from "./timing.ts";
import { captureServerEvent } from "../_shared/posthogServer.ts";

interface ReceiptPart {
  data: string;      // base64-encoded bytes
  mediaType: string; // image/* or application/pdf
}

interface ExtractRequest {
  files?: ReceiptPart[];
  imageBase64?: string;
  mediaType?: string;
  storagePath?: string;
  groupId?: string | null;
  /**
   * "summary" = the quick read for "Split one amount" (payee, kind, total). "both" = that and the itemized
   * scan from one upload, streamed (combined.ts). Absent = the itemized scan.
   */
  mode?: "summary" | "both";
  /**
   * A web group-page guest, already resolved by `web-claim` from their invite token + browser session.
   * Trusted ONLY when the caller's bearer is the service role key (see `isServiceCaller`): a browser can
   * put anything in a body, and naming a session here must never buy a paid scan on its own.
   */
  webGuest?: { sessionId: string; userId: string };
}

/** Per-guest and per-group caps for web guests: tighter than the app's 20/hour because the link is public. */
const GUEST_SCANS_PER_HOUR = 5;
const GROUP_GUEST_SCANS_PER_DAY = 30;

/** True when the request comes from another of our edge functions, holding the service role key. */
function isServiceCaller(req: Request): boolean {
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  return !!key && req.headers.get("Authorization") === `Bearer ${key}`;
}

/** One model pass. `truncated` means the response stopped on max_tokens, so `receipt` may be a partial object. */
interface Pass {
  receipt: Receipt | null;
  truncated: boolean;
  usage: { inputTokens: number; outputTokens: number };
  /** The tool input verbatim, stored in the ledger for diagnosis. */
  rawInput: unknown;
}

/**
 * Thrown by extractWithModel on a non-OK Anthropic response. `retryable` distinguishes a transient
 * failure (worth trying the next tier / letting the client retry) from an account-level failure that
 * will fail identically on every future call until a human fixes it (bad/revoked key, exhausted
 * credit) -- see classifyAnthropicFailure below.
 */
class AnthropicCallError extends Error {
  readonly status: number;
  readonly retryable: boolean;

  // Plain fields rather than parameter properties: the test runner strips types and rejects those.
  constructor(message: string, status: number, retryable: boolean) {
    super(message);
    this.status = status;
    this.retryable = retryable;
  }
}

/**
 * 401/403 mean the key itself is bad or revoked; a 400 whose body mentions credit/billing means the
 * account is out of funds. None of these get better on retry, on the next tier (same key), or ever
 * without a human changing the Anthropic account -- unlike 429 (rate limited) or 5xx (overloaded),
 * which are worth retrying.
 */
function classifyAnthropicFailure(status: number, bodyText: string): boolean {
  if (status === 401 || status === 403) return false;
  if (status === 400 && /credit|billing|balance/i.test(bodyText)) return false;
  return true; // 429, 5xx, and any other 4xx we haven't seen a reason to treat as terminal
}

// A Claude content block for one receipt page — a PDF renders as a document, everything else as an image.
function pageBlock(part: ReceiptPart) {
  const source = { type: "base64", media_type: part.mediaType, data: part.data };
  return part.mediaType === "application/pdf"
    ? { type: "document", source }
    : { type: "image", source };
}

// Two tiers. The PRIMARY handles the overwhelming majority of scans in one round trip: thinking is
// explicitly OFF, so the entire token budget goes to the record_receipt JSON and nothing is spent
// deliberating about a task that is pure transcription. The ESCALATION only runs when the primary's draft
// fails isValidDraft(), and it is the one place we pay for reasoning (adaptive thinking at medium effort)
// and for the pricier model. It is additionally gated by the org-wide circuit breaker (see
// checkEscalationBreaker) since it's the expensive path.
//
// `max_tokens` bounds thinking + tool output together, so each tier's budget is sized for its thinking
// mode, not just for the JSON. A receipt's record_receipt payload is small (a 40-line bill is well under
// 2k tokens), so these ceilings exist purely to make truncation impossible.
const TIERS = [
  {
    name: "primary",
    model: "claude-sonnet-5",
    maxTokens: 8192,
    thinking: { type: "disabled" },
    effort: "low",
  },
  {
    name: "escalation",
    model: "claude-opus-5",
    maxTokens: 16000,
    thinking: { type: "adaptive" },
    effort: "medium",
  },
] as const;

// The quick read is a short classification plus one transcribed total, so the cheapest model with thinking
// off at low effort is enough, and a 2048 ceiling is several times the record_expense payload.
const SUMMARY_TIER = {
  name: "summary",
  model: "claude-haiku-5-5",
  maxTokens: 2048,
  thinking: { type: "disabled" },
  effort: "low",
} as const;

// The first draft of the items (mode "both"): it reaches the phone about a second before the primary's, and only
// when it adds up to the printed total. The primary still reads the photo and has the last word, so this tier is
// never the answer on its own.
const DRAFT_TIER = {
  name: "draft",
  model: "claude-haiku-5-5",
  maxTokens: 8192,
  thinking: { type: "disabled" },
  effort: "low",
} as const;

// Per-model pricing for the cost ledger, in MICROS OF A DOLLAR per token (1,000,000 micros = $1) so
// `cost_micros` stays an exact integer instead of an accumulating float. Rates checked 2026-08-02
// against the Anthropic pricing page -- they change; if a cost figure looks wrong, check this table
// against the console before suspecting the token counts.
const MODEL_RATES_MICROS_PER_TOKEN: Record<string, { input: number; output: number }> = {
  "claude-sonnet-5": { input: 2, output: 10 }, // checked 2026-12-29
  "claude-opus-5": { input: 5, output: 25 },
  // $0.10 / $0.50 per MTok, checked 2026-11-19. Fractional micros per token, so cost rounds at the end.
  "claude-haiku-5-5": { input: 0.1, output: 0.5 },
};

function tokenCostMicros(model: string, inputTokens: number, outputTokens: number): number {
  const rate = MODEL_RATES_MICROS_PER_TOKEN[model];
  if (!rate) return 0; // unpriced model -- log $0 rather than throw and lose the scan over a pricing gap
  return Math.round(inputTokens * rate.input + outputTokens * rate.output);
}

// Org-wide cap on escalation-tier calls in a rolling 24h window, independent of the per-user
// receipt_scan_log limit below. Env-overridable (the env var keeps its original name so deployed
// environments don't need reconfiguring); 200/day is a starting default, not a measured number.
const ESCALATION_DAILY_CAP = Number(Deno.env.get("OPUS_DAILY_CAP") ?? "200");

// A label a model reaches for when it gives up and lumps the whole bill into one generic line instead
// of actually itemizing — the exact "receipt: $47.32" degenerate failure.
//
// Matched against the WHOLE normalized label, not as a substring. Substring matching was a false-positive
// machine: "total" is inside "Totally Loaded Fries", "bill" is inside "Billy Burger", "items" is inside
// "Items Bar Combo". Every one of those is a perfectly good line on a perfectly good receipt, and each one
// used to condemn the draft and force the full escalation. The lumping failure this guards against
// produces a bare label, so whole-label matching still catches it.
const GENERIC_LABELS = new Set([
  "receipt", "total", "subtotal", "bill", "purchase", "purchases", "items", "item",
  "misc", "miscellaneous", "n/a", "na", "order", "amount", "charge",
]);

/** Lowercased, punctuation-stripped, whitespace-collapsed — so "Receipt Total:" and "receipt total" match. */
function normalizeLabel(label: string): string {
  return String(label ?? "").toLowerCase().replace(/[^a-z0-9 ]+/g, " ").replace(/\s+/g, " ").trim();
}

/**
 * Catches the "gave up and lumped everything into one line" failure mode, which reconciles PERFECTLY
 * (one item priced at exactly the total) and so is invisible to the reconciliation alone — this needs its
 * own check. Independent of it: a receipt can reconcile and still be degenerate.
 */
function isDegenerate(receipt: Receipt, math: BillMath, pageCount: number): boolean {
  const items = receipt.items ?? [];
  if (items.length === 0) return true;
  if (items.some((it) => GENERIC_LABELS.has(normalizeLabel(it.label)))) return true;
  const e = math.extras;
  const noExtras = !e.tax_subunits && !e.gratuity_subunits && !e.tip_subunits && !e.discount_subunits && !e.other_subunits;
  if (items.length === 1 && noExtras && items[0].line_total_subunits === math.printedTotal) return true;
  // A multi-page bill that collapses to one line is almost certainly a lumping failure, not a real
  // one-item receipt that happened to span several photos.
  if (pageCount > 1 && items.length <= 1) return true;
  return false;
}

/**
 * A draft that read the item NAMES but none of the prices, so the user lands on a bill of real dishes at
 * 0.00 each. It looks like a successful scan, and the original gate had no check for it at all — a
 * truncated tool_use payload sailed straight through to the client, whose `= 0` field defaults finished
 * the job silently.
 *
 * One priced line is the bar, not all of them: a genuinely comped or free line at 0 is legitimate.
 */
function hasAmounts(receipt: Receipt): boolean {
  return (receipt.items ?? []).some((it) => (it.line_total_subunits ?? 0) > 0);
}

/**
 * The three gates. `math.reconciles` is the load-bearing one, and it now compares OUR sum of the model's
 * readings against the grand total PRINTED on the receipt — two quantities the model cannot bring into
 * agreement by adjusting one of them, because it does not compute either.
 *
 * There is exactly one reconciliation branch, on purpose. The previous version had a second: the lines
 * against the model's own `subtotal` field, whose schema description told the model that field "must equal
 * the sum of every line_total_subunits above". A model that misread every line still summed its own
 * misreadings and matched itself, so the branch could not fail — and a bill $9.50 short of its printed
 * total shipped as `verified: true` on one tier with no warning (receipt_scan_log outcome "ok"). Printed
 * subtotals are now diagnostics only (`math.printedSubtotals`) and validate nothing.
 *
 * **Never add a gate whose two sides both come from the model.** It cannot fail, and it will read like
 * safety in the diff.
 */
function isValidDraft(receipt: Receipt, math: BillMath, pageCount: number): boolean {
  return hasAmounts(receipt) && !isDegenerate(receipt, math, pageCount) && math.reconciles;
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json({ error: "POST only" }, 405);

  const apiKey = Deno.env.get("ANTHROPIC_API_KEY");
  if (!apiKey) return json({ configured: false, reason: "ANTHROPIC_API_KEY not set" }, 200);

  let payload: ExtractRequest;
  try {
    const multipart = (req.headers.get("Content-Type") ?? "").startsWith("multipart/form-data");
    payload = multipart ? await readUpload(req) : await req.json();
  } catch {
    return json({ error: "invalid request body" }, 400);
  }

  const scan = await admit(req, apiKey, payload);
  if (scan instanceof Response) return scan;
  if (payload.mode === "both") return readBoth(scan);
  const answer = payload.mode === "summary" ? await readSummary(scan) : await readItems(scan, RECEIPT_TOOL);
  afterReply(record(scan, answer));
  return json(answerBody(scan, answer), answer.status);
});

/** One photo that passed every check: whose it is, its ledger row, and what reading it has cost so far. */
interface Scan {
  apiKey: string;
  pages: ReceiptPart[];
  groupId: string;
  callerId: string;
  isGuest: boolean;
  logClient: SupabaseClient;
  /** The `receipt_scan_log` row, inserted before any paid call. One per photo, however many reads it gets. */
  scanId: string;
  startedAt: number;
  timing: ScanTiming;
  inputTokens: number;
  outputTokens: number;
  costMicros: number;
}

/** What one read concluded: the reply for the app, and what the ledger keeps. */
interface Answer {
  outcome: string;
  status: number;
  body: Record<string, unknown>;
  durationMs: number;
  tiersUsed: string[];
  rawDraft?: unknown;
  residual?: number;
  verified?: boolean;
  subtotalRelabeled?: boolean;
  taxIncluded?: boolean;
  /** The bill behind `body.receipt`, for comparing against the first draft. */
  bill?: Bill;
  /** What the quick read knows that an items-only read leaves out. */
  header?: Header;
}

/** A transcription with our arithmetic over it. */
interface Bill {
  receipt: Receipt;
  math: BillMath;
}

function answerBody(scan: Scan, answer: Answer): Record<string, unknown> {
  return { ...answer.body, scanId: scan.scanId };
}

function charge(scan: Scan, model: string, usage: Pass["usage"]): void {
  scan.inputTokens += usage.inputTokens;
  scan.outputTokens += usage.outputTokens;
  scan.costMicros += tokenCostMicros(model, usage.inputTokens, usage.outputTokens);
}

/**
 * The quick read, the first draft and the itemized read of one photo, streamed as each is ready.
 *
 * The first draft is one line with `part: "draft"`, sent at most once: the draft tier's items when they add up to
 * the printed total, or else the primary's when they do not and the stronger model is about to run. The app shows
 * it as unconfirmed until the `items` line arrives. An app older than the line ignores it.
 */
function readBoth(scan: Scan): Response {
  const summary = readSummary(scan);
  const header = summary.then((s) => s.header);
  let send: ((line: PartLine) => void) | null = null;
  let shown: Bill | null = null;
  let answered = false;
  const show: ShowDraft = async (bill, verified) => {
    if (shown || answered) return;
    shown = bill;
    const receipt = clientReceipt(bill, await header);
    if (!answered) send?.({ part: "draft", status: 200, body: { configured: true, receipt, verified, scanId: scan.scanId } });
  };
  const draft = readDraft(scan, show);
  const items = readItems(scan, ITEMS_TOOL, header, show).finally(() => (answered = true));
  // Held open past the reply, and past the app hanging up when the quick read says there is nothing to itemize,
  // so the row always gets the cost of all three reads.
  afterReply(Promise.all([summary, items, draft]).then(([quick, answer, rawDraft]) =>
    record(scan, answer, {
      quick_read: quick.rawDraft ?? null,
      first_draft: rawDraft,
      first_draft_result: !shown ? "not_shown" : answer.bill && sameMoney(shown, answer.bill) ? "confirmed" : "changed",
    })
  ));
  return streamParts({
    summary: async () => {
      const answer = await summary;
      return json(answerBody(scan, answer), answer.status);
    },
    items: async (emit) => {
      send = emit;
      const answer = await items;
      return json(answerBody(scan, answer), answer.status);
    },
  });
}

/** Offers the app a draft before the scan is finished. */
type ShowDraft = (bill: Bill, verified: boolean) => Promise<void>;

/** Reads the items with the cheap tier and shows them if they add up. Its failure costs the user nothing. */
async function readDraft(scan: Scan, show: ShowDraft): Promise<unknown> {
  try {
    const pass = await scan.timing.time(DRAFT_TIER.name, DRAFT_TIER.model, "first", () => extractWithModel(scan, DRAFT_TIER, ITEMS_TOOL));
    charge(scan, DRAFT_TIER.model, pass.usage);
    if (pass.receipt?.is_receipt && !pass.truncated) {
      const bill = addUp(DRAFT_TIER.name, withoutLeadingCounts(pass.receipt));
      if (isValidDraft(bill.receipt, bill.math, scan.pages.length)) await show(bill, true);
    }
    return pass.rawInput;
  } catch (e) {
    console.error(`extract-receipt: draft (${DRAFT_TIER.model}) failed: ${(e as Error).message}`);
    return null;
  }
}

/** Finishes [work] after the reply is sent, so bookkeeping never adds to the user's wait. */
function afterReply(work: Promise<unknown>): void {
  const done = work.catch((e) => console.error(`extract-receipt: background work failed: ${(e as Error).message}`));
  (globalThis as { EdgeRuntime?: { waitUntil(p: Promise<unknown>): void } }).EdgeRuntime?.waitUntil(done);
}

/**
 * Every check a photo must pass before anything is spent on it, once per photo. Returns the refusal, or the scan
 * with its ledger row already written. [req] is used for its headers only; its body is already in [payload].
 */
async function admit(req: Request, apiKey: string, payload: ExtractRequest): Promise<Scan | Response> {
  // Resolve the receipt pages: a `files` array, a single inline image, or a download from the receipts
  // bucket with the service role. All resolved pages OCR together as one bill.
  let pages: ReceiptPart[] = payload.files ?? [];
  if (pages.length > 8) return json({ error: "Too many pages — scan up to 8 pages per receipt." }, 400);
  if (pages.length === 0 && payload.imageBase64) {
    pages = [{ data: payload.imageBase64, mediaType: payload.mediaType ?? "image/jpeg" }];
  }
  if (pages.length === 0 && payload.storagePath) {
    const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
    // The bucket is OURS, never the caller's: this download runs with the service role, so letting the
    // path name its own bucket would be a read primitive for every private bucket in the project.
    const path = payload.storagePath.replace(/^\/+/, "").replace(/^receipts\//, "");
    if (path.length === 0 || path.split("/").includes("..")) {
      return json({ error: "invalid storagePath" }, 400);
    }
    const { data, error } = await supabase.storage.from("receipts").download(path);
    if (error || !data) return json({ error: `download failed: ${error?.message ?? "no data"}` }, 400);
    pages = [{ data: b64encode(new Uint8Array(await data.arrayBuffer())), mediaType: data.type || "image/jpeg" }];
  }
  if (pages.length === 0) return json({ error: "files, imageBase64, or storagePath required" }, 400);

  // groupId is REQUIRED as of Evenly Pro (PRO_PASS_SPEC.md §7). It began as an optional analytics
  // attribution field, but it is now the quota key: a nullable quota key is simply a bypass, since
  // omitting one field would buy unlimited scans. Both in-app call sites already send a real group id
  // (LedgerRoutes.kt, BillRoutes.kt), so requiring it breaks no shipped client.
  const groupId = payload.groupId ?? null;
  if (!groupId) return json({ error: "groupId required" }, 400);

  const serviceClient = createClient(
    Deno.env.get("SUPABASE_URL")!,
    Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,
  );

  // Two kinds of caller. An app user authenticates with their OWN user JWT (P1 #11), so `auth.uid()` and
  // the RLS-scoped log queries resolve to them. A web guest has no auth user: `web-claim` resolves them
  // and calls here with the service role, and their ledger rows carry `web_session_id` instead.
  const guest = payload.webGuest && isServiceCaller(req) ? payload.webGuest : null;
  let callerId: string;
  let logClient: SupabaseClient;
  let principal: ScanPrincipal;
  if (guest) {
    callerId = guest.userId;
    logClient = serviceClient;
    principal = { web_session_id: guest.sessionId };
  } else {
    const authHeader = req.headers.get("Authorization") ?? "";
    const callerClient = createClient(
      Deno.env.get("SUPABASE_URL")!,
      Deno.env.get("SUPABASE_ANON_KEY")!,
      { global: { headers: { Authorization: authHeader } } },
    );
    const { data: userData } = await callerClient.auth.getUser();
    // Require a real user. An anon-key-only caller (the old client) resolves no user; without this the whole
    // rate limit was skipped, so anyone with the shipped anon key got unlimited paid calls (P1 #11).
    if (!userData?.user?.id) return json({ error: "unauthorized" }, 401);
    callerId = userData.user.id;
    logClient = callerClient;
    principal = { user_id: callerId };
  }

  // Per-caller rate limit on this paid, Claude-vision-backed endpoint: 20 scans/hour for an app user, and
  // for a web guest 5/hour each plus 30/day across every guest in the group, since anyone holding the link
  // can make a new guest.
  const oneHourAgo = new Date(Date.now() - 60 * 60 * 1000).toISOString();
  // Exclude rows logged for a REJECTED (rate_limited) attempt from the count itself — otherwise a blocked
  // request would consume a slot of the very limit that blocked it. `.or` (not `.neq`) because a bare
  // `outcome <> 'rate_limited'` also drops still-in-flight rows, whose outcome is null.
  const notRejected = "outcome.is.null,outcome.neq.rate_limited";
  // The caller must actually be in the group. Without this, anyone could charge OCR usage to a group
  // they cannot access. A guest's placeholder is an ACTIVE member like anyone else. Started here so it runs
  // alongside the rate check; both answers are still required before anything is spent.
  const membershipCheck = Promise.resolve(
    serviceClient
      .from("members")
      .select("id")
      .eq("group_id", groupId)
      .eq("user_id", callerId)
      .eq("status", "ACTIVE")
      .maybeSingle(),
  );
  let overLimit: boolean;
  if (guest) {
    const oneDayAgo = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    const [mine, group] = await Promise.all([
      serviceClient.from("receipt_scan_log").select("id", { count: "exact", head: true })
        .eq("web_session_id", guest.sessionId).gt("created_at", oneHourAgo).or(notRejected),
      serviceClient.from("receipt_scan_log").select("id", { count: "exact", head: true })
        .eq("group_id", groupId).not("web_session_id", "is", null).gt("created_at", oneDayAgo).or(notRejected),
    ]);
    // Fail CLOSED: if we can't read the window we don't know if the caller is over the limit, so refuse
    // rather than let an error open the floodgates on a paid endpoint.
    if (mine.error || group.error) return json({ error: "rate check unavailable — try again shortly." }, 503);
    overLimit = (mine.count ?? 0) >= GUEST_SCANS_PER_HOUR || (group.count ?? 0) >= GROUP_GUEST_SCANS_PER_DAY;
  } else {
    const { count, error: countError } = await logClient
      .from("receipt_scan_log")
      .select("id", { count: "exact", head: true })
      .eq("user_id", callerId)
      .gt("created_at", oneHourAgo)
      .or(notRejected);
    if (countError) return json({ error: "rate check unavailable — try again shortly." }, 503);
    overLimit = (count ?? 0) >= 20;
  }
  if (overLimit) {
    // Blocked scans are otherwise invisible: we're turning users away and had no record of how often.
    // Best-effort only (a logging hiccup must not change the 429 the caller already earned).
    await logImmediateOutcome(logClient, principal, groupId, pages.length, "rate_limited");
    return json({ error: "Too many scans — try again in a bit." }, 429);
  }

  const { data: membership, error: memberError } = await membershipCheck;
  // Fail closed, same reasoning as the rate-limit read: an unreadable membership means we cannot say
  // this scan is allowed, and this endpoint costs real money.
  if (memberError) return json({ error: "membership check unavailable — try again shortly." }, 503);
  if (!membership) return json({ error: "not a member of this group" }, 403);

  // Log the scan before the paid call so cost and reliability remain observable. A failing insert also
  // fails closed because the service should not spend a call it cannot account for. One log entry covers the
  // whole scan even when the escalation below runs too, so a hard photo isn't two slots.
  // `.select("id").single()` captures the row so it can be completed with cost/outcome below and returned
  // to the caller as `scanId`.
  const { data: insertedRow, error: logError } = await logClient
    .from("receipt_scan_log")
    .insert({ ...principal, group_id: groupId, page_count: pages.length })
    .select("id")
    .single();
  if (logError || !insertedRow) return json({ error: "rate log unavailable — try again shortly." }, 503);
  const startedAt = Date.now();
  return {
    apiKey,
    pages,
    groupId,
    callerId,
    isGuest: guest !== null,
    logClient,
    scanId: insertedRow.id as string,
    startedAt,
    timing: new ScanTiming(startedAt),
    inputTokens: 0,
    outputTokens: 0,
    costMicros: 0,
  };
}

// Completes the ledger row behind a reply. Best-effort: a ledger write failure is logged and swallowed, never
// surfaced to the user — the opposite of the pre-call insert in `admit`, which correctly fails closed. The
// asymmetry is deliberate: that insert protects the rate limit itself, this update is bookkeeping after the
// paid call already happened.
//
// `raw_draft` / `residual_subunits` / `verified` exist because the 2026-08-08 postmortem could only
// INFER what the model had done: the ledger recorded that a scan passed, and nothing recorded what it
// returned. `raw_draft` is the tool input verbatim, before normalization, so the next diagnosis is a
// query. `residual_subunits` is our computed total minus the printed one, which makes "are misreads
// getting worse" answerable across scans rather than one screenshot at a time. For mode "both", [reads] adds
// what the quick read and the first draft returned, and whether the itemized read agreed with that draft.
async function record(scan: Scan, answer: Answer, reads?: Record<string, unknown>): Promise<void> {
  const { error } = await scan.logClient
    .from("receipt_scan_log")
    .update({
      group_id: scan.groupId,
      outcome: answer.outcome,
      tiers_used: answer.tiersUsed,
      input_tokens: scan.inputTokens,
      output_tokens: scan.outputTokens,
      cost_micros: scan.costMicros,
      duration_ms: answer.durationMs,
      completed_at: new Date().toISOString(),
      raw_draft: reads ? { ...(answer.rawDraft as object | null ?? {}), ...reads } : answer.rawDraft ?? null,
      residual_subunits: answer.residual ?? null,
      verified: answer.verified ?? null,
    })
    .eq("id", scan.scanId);
  if (error) console.error(`extract-receipt: failed to complete scan log ${scan.scanId} (${answer.outcome}): ${error.message}`);
  // Mirrors this same row into PostHog (ANALYTICS_PLAN_C_JOURNEY_AND_CLAIMING.md §4) so cost, latency,
  // and fallback rate are visible in PostHog's LLM observability dashboards without a Supabase query.
  // Best-effort and inert with no POSTHOG_API_KEY set, same as the ledger write above it — written right
  // beside it so the two can't drift apart from a partial edit.
  // A throwaway ID and no scan or group ID: usage data must not be traceable to a person (privacy policy).
  // Per-user cost lives in `receipt_scan_log`.
  await captureServerEvent(crypto.randomUUID(), "scan_model_completed", {
    $process_person_profile: false,
    outcome: answer.outcome,
    tiers_used: answer.tiersUsed,
    is_fallback: answer.tiersUsed.length > 1,
    subtotal_relabeled: answer.subtotalRelabeled ?? false,
    tax_included: answer.taxIncluded ?? false,
    ...(reads ? { first_draft_result: reads.first_draft_result } : {}),
    input_tokens: scan.inputTokens,
    output_tokens: scan.outputTokens,
    cost_micros: scan.costMicros,
    duration_ms: answer.durationMs,
    ...scan.timing.properties(),
  });
}

/** The quick read: one Haiku pass, no escalation. Never throws. */
async function readSummary(scan: Scan): Promise<Answer> {
  const answer = (outcome: string, body: Record<string, unknown>, status: number, more: Partial<Answer> = {}): Answer => ({
    outcome, body, status, durationMs: Date.now() - scan.startedAt, tiersUsed: [SUMMARY_TIER.name], ...more,
  });
  try {
    const pass = await scan.timing.time(SUMMARY_TIER.name, SUMMARY_TIER.model, "first", () => summarizeWithModel(scan.apiKey, scan.pages));
    charge(scan, SUMMARY_TIER.model, pass.usage);
    const rawDraft = pass.raw;
    if (pass.truncated || pass.raw === null) return answer("summary_unreadable", { configured: true, noReceipt: true }, 200, { rawDraft });
    if (pass.raw.is_expense === false) return answer("not_receipt", { configured: true, noReceipt: true }, 200, { rawDraft });
    const summary = normalizeSummary(pass.raw);
    const header = headerOf(summary);
    if (!isUsableSummary(summary)) return answer("summary_unreadable", { configured: true, noReceipt: true }, 200, { rawDraft });
    return answer("ok", { configured: true, summary }, 200, { rawDraft, header });
  } catch (e) {
    const message = (e as Error).message ?? "summary failed";
    console.error(`extract-receipt: summary (${SUMMARY_TIER.model}) failed: ${message}`);
    if (e instanceof AnthropicCallError && !e.retryable) {
      await alertOpsOnce(
        "extract_receipt_unavailable",
        `Evenly: receipt scanning is down (extract-receipt summary, ${e.status}: ${message}). Check ANTHROPIC_API_KEY / credit balance.`,
      );
      return answer("unavailable", { configured: false, reason: message }, 200);
    }
    return answer("failed", { error: "Couldn't read that one. Try again." }, 502);
  }
}

/** Our arithmetic over a transcription, with the three provable misreads repaired (billMath.ts). */
function addUp(tier: string, transcribed: Receipt): Bill & { subtotalRelabeled: boolean; taxIncluded: boolean } {
  let receipt = transcribed;
  let math = computeBill(receipt);
  const repaired = relabelDoubleCountedSubtotals(receipt, math);
  if (repaired) {
    console.info(
      `extract-receipt: ${tier} filed a subtotal as a charge; relabeled ` +
        `(computed=${fmt(math.computedTotal)}, printed=${fmt(math.printedTotal)})`,
    );
    receipt = repaired;
    math = computeBill(repaired);
  }
  const inclusive = relabelIncludedTaxes(receipt, math);
  if (inclusive) {
    console.info(
      `extract-receipt: ${tier} prices already include tax ` +
        `(computed=${fmt(math.computedTotal)}, printed=${fmt(math.printedTotal)})`,
    );
    receipt = inclusive;
    math = computeBill(inclusive);
  }
  const deduplicated = relabelRepeatedLines(receipt, math);
  if (deduplicated) {
    console.info(`extract-receipt: ${tier} recorded one charge or discount twice; repeat dropped`);
    receipt = deduplicated;
    math = computeBill(deduplicated);
  }
  return { receipt, math, subtotalRelabeled: repaired !== null, taxIncluded: inclusive !== null };
}

/**
 * The itemized read. With [tool] = `ITEMS_TOOL` the model leaves the header out and [header] fills it in. [show]
 * gets the first draft that does not add up, so the app has something on screen while the stronger model runs.
 */
async function readItems(
  scan: Scan,
  tool: typeof RECEIPT_TOOL | typeof ITEMS_TOOL,
  header?: Promise<Header | undefined>,
  show?: ShowDraft,
): Promise<Answer> {
  const { pages } = scan;
  const tiersUsed: string[] = [];
  let subtotalRelabeled = false;
  let taxIncluded = false;
  /** The first draft that failed to add up. Kept in the ledger, or a later tier's answer hides the misread. */
  let rejectedDraft: unknown = null;

  function finish(
    outcome: string,
    body: Record<string, unknown>,
    status: number,
    ledger: { rawDraft?: unknown; residual?: number; verified?: boolean; bill?: Bill } = {},
  ): Answer {
    const rawDraft = rejectedDraft && ledger.rawDraft && ledger.rawDraft !== rejectedDraft
      ? { ...(ledger.rawDraft as object), rejected_draft: rejectedDraft }
      : ledger.rawDraft;
    return { outcome, body, status, durationMs: Date.now() - scan.startedAt, tiersUsed, subtotalRelabeled, taxIncluded, ...ledger, rawDraft };
  }

  // Primary first, escalation only if it's needed. A tier that reports is_receipt:false ends everything
  // immediately (no further paid calls), since a non-receipt photo doesn't get more "receipt-y" on a
  // stronger model. A tier whose draft doesn't pass isValidDraft() escalates. The escalation tier is
  // additionally gated by the org-wide circuit breaker.
  let last: Bill | null = null;
  // The tool input, verbatim, behind the reading we ended up keeping. Stored for diagnosis.
  let lastRawDraft: unknown = null;
  let lastError: string | null = null;
  // Set when a tier's call fails in a way retrying (the next tier, or the client hitting "try again")
  // can never fix — a bad/revoked key or exhausted credit. Both tiers share the one ANTHROPIC_API_KEY,
  // so once this fires there is no point spending the escalation tier's call too; see the `break` below.
  let terminalFailure: AnthropicCallError | null = null;
  // We're declining the priciest tier, which is itself worth counting — "how often do we say no". Doesn't
  // short-circuit the response: the primary's best-effort draft (if any) still ships below, same as before
  // this ledger existed — a declined escalation is never a silent dead end for the user.
  let breakerTripped = false;
  for (const tier of TIERS) {
    if (tier.name === "escalation") {
      breakerTripped = await checkEscalationBreaker();
      if (breakerTripped) break;
    }

    // A failure on ONE tier is not a failure of the scan. This used to return 502 immediately, so a
    // transient 429/529 from the primary model, or a request parameter the primary rejects, took the whole
    // scan down even though the escalation tier would have answered fine. Remember the error and only
    // surface it if every tier fails.
    let pass: Pass;
    try {
      pass = await scan.timing.time(tier.name, tier.model, "first", () => extractWithModel(scan, tier, tool));
    } catch (e) {
      scan.timing.handoff("error");
      lastError = (e as Error).message ?? "extraction failed";
      console.error(`extract-receipt: ${tier.name} (${tier.model}) failed: ${lastError}`);
      if (e instanceof AnthropicCallError && !e.retryable) {
        terminalFailure = e;
        break; // same key on every tier — escalating would just fail the same way
      }
      continue;
    }

    // Every tier that actually ran cost money, including one that returned is_receipt:false or truncated —
    // account for it before any early return below.
    tiersUsed.push(tier.name);
    charge(scan, tier.model, pass.usage);

    if (pass.receipt === null) {
      scan.timing.handoff("no_output");
      continue; // no tool_use block at all, so try the next tier
    }

    if (pass.receipt.is_receipt === false) {
      return finish("not_receipt", { configured: true, noReceipt: true }, 200);
    }

    if (tier.name === "escalation") {
      // Log the escalation AFTER a successful call, since the breaker check above already gated
      // whether we're allowed to spend here. This just records that we did, for the next check.
      await logEscalation(scan.isGuest ? null : scan.callerId);
    }

    // A `max_tokens` stop means the tool JSON was cut off mid-object, so the fields that didn't make it
    // are simply absent. That parses cleanly and looks like a real draft, which is exactly how a bill of
    // correctly-read item names with 0.00 in every amount used to reach the user. Never trust a truncated
    // pass and never keep it as the fallback: escalate instead, and if the escalation also truncates we
    // would rather return nothing usable than a confidently wrong bill.
    if (pass.truncated) {
      console.warn(`extract-receipt: ${tier.name} (${tier.model}) stopped on max_tokens; draft discarded`);
      scan.timing.handoff("truncated");
      continue;
    }

    // ── Reconcile, with no re-read ───────────────────────────────────────────────────────────────
    // We add the transcription up (billMath.ts) and compare it against the grand total PRINTED on the
    // receipt. Until 2026-12-11 a mismatch got one re-read by the same model before escalating. Of the 13
    // scans that ever got one, 3 (one receipt, three scans) were rescued and 10 escalated anyway, so it
    // mostly cost ~4s on every slow scan. The escalation tier's own re-read never rescued one at all. The
    // commonest mismatch is now repaired in code instead: a printed subtotal filed as a charge.
    const rawDraft: unknown = pass.rawInput;
    const bill = addUp(tier.name, pass.receipt);
    subtotalRelabeled ||= bill.subtotalRelabeled;
    taxIncluded ||= bill.taxIncluded;
    const { receipt, math } = bill;

    last = bill;
    lastRawDraft = rawDraft;
    if (isValidDraft(receipt, math, pages.length)) {
      return finish(
        "ok",
        { configured: true, receipt: clientReceipt(bill, await header), verified: true },
        200,
        { rawDraft, residual: math.residual, verified: true, bill },
      );
    }
    // Not awaited: the stronger model starts at once.
    if (tier.name === "primary" && hasAmounts(receipt) && !isDegenerate(receipt, math, pages.length)) void show?.(bill, false);
    rejectedDraft ??= rawDraft;
    scan.timing.handoff("unreconciled");
    console.warn(
      `extract-receipt: ${tier.name} draft not verified ` +
        `(items=${receipt.items?.length ?? 0}, priced=${hasAmounts(receipt)}, ` +
        `computed=${fmt(math.computedTotal)}, printed=${fmt(math.printedTotal)}, ` +
        `residual=${fmt(math.residual)})`,
    );
  }

  if (last === null) {
    // Not "we had bad luck reading a photo" — the account itself can't reach Anthropic at all, and
    // will fail identically for every user until a human fixes the key/credit. Route it through the
    // same `configured: false` shape as the "key not set" case above so the client's existing
    // ScanOutcome.Unavailable handling picks it up (no retry button, straight to manual entry), and
    // page the owner since this is invisible otherwise.
    if (terminalFailure) {
      await alertOpsOnce(
        "extract_receipt_unavailable",
        `Evenly: receipt scanning is down (extract-receipt, ${terminalFailure.status}: ${terminalFailure.message}). Check ANTHROPIC_API_KEY / credit balance.`,
      );
      return finish("unavailable", { configured: false, reason: terminalFailure.message }, 200);
    }
    return finish(breakerTripped ? "breaker_open" : "failed", { error: lastError ?? "model did not return structured output" }, 502);
  }

  // A draft with item names but no prices anywhere is not a partial success, it is a failed read wearing
  // a success costume. Handing it back fills the editor with real dishes at 0.00 and a 0.00 total, which
  // reads as "the scan worked, the bill was free" rather than "try again". Route it to the same
  // couldn't-read state as an unreadable photo so the user gets the retry and manual-entry actions.
  if (!hasAmounts(last.receipt)) {
    console.warn("extract-receipt: best draft had no priced lines; reporting as unreadable");
    return finish(
      breakerTripped ? "breaker_open" : "invalid_draft",
      { configured: true, noReceipt: true },
      200,
      { rawDraft: lastRawDraft, residual: last.math.residual, verified: false },
    );
  }

  // Both tiers ran (or the breaker tripped) and neither produced a draft that reconciled. Return the best
  // available guess, from the most capable tier actually reached, flagged as unverified rather than
  // silently trusted. The client always lands on an editable draft (never a dead end); this just tells it
  // to show a "please check the amounts" notice instead of a quiet success.
  return finish(
    breakerTripped ? "breaker_open" : "invalid_draft",
    { configured: true, receipt: clientReceipt(last, await header), verified: false },
    200,
    { rawDraft: lastRawDraft, residual: last.math.residual, verified: false, bill: last },
  );
}

/**
 * The transcription + our arithmetic -> the wire shape the app speaks. `summary` is an extraction detail
 * the app never sees; it is flattened here into the bill's five extras. Nothing in this function computes
 * anything the model was asked to compute — `math` arrived from billMath.ts.
 *
 * `other_charges_subunits` carries a printed charge that is none of the other four: a delivery fee, a
 * bottle deposit, a bag fee, a card surcharge. It briefly had no home and was folded into gratuity to keep
 * the bill's total honest, which meant the amount was right and the label on the user's screen was a lie.
 * It is a real column now, end to end, splitting proportionally like tax (domain/AGENTS.md).
 */
function clientReceipt({ receipt, math }: Bill, header: Header = receipt) {
  return {
    currency: receipt.currency,
    items: receipt.items,
    tax_subunits: math.extras.tax_subunits,
    gratuity_subunits: math.extras.gratuity_subunits,
    tip_subunits: math.extras.tip_subunits,
    discount_subunits: math.extras.discount_subunits,
    other_charges_subunits: math.extras.other_subunits,
    detected_total_subunits: math.printedTotal,
    // Header facts for the app's suggested bill name. Optional on the wire: an older app ignores them.
    merchant_name: header.merchant_name ?? null,
    venue_kind: header.venue_kind ?? null,
    printed_time: header.printed_time ?? null,
    printed_date: header.printed_date ?? null,
  };
}

/** True if the org-wide daily escalation cap has been reached. Fails CLOSED (skips the pricey tier) on error. */
async function checkEscalationBreaker(): Promise<boolean> {
  const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
  const dayAgo = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
  const { count, error } = await supabase
    .from("receipt_opus_escalations")
    .select("id", { count: "exact", head: true })
    .gt("created_at", dayAgo);
  if (error) return true; // can't verify we're under the cap, so don't spend on the priciest tier
  return (count ?? 0) >= ESCALATION_DAILY_CAP;
}

/** [userId] is null for a web guest, who has no auth user to point at; the row still counts for the breaker. */
async function logEscalation(userId: string | null): Promise<void> {
  const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
  await supabase.from("receipt_opus_escalations").insert({ user_id: userId });
}

const OPS_ALERT_COOLDOWN_MS = 60 * 60 * 1000;

/**
 * Posts `message` to the ops Slack channel, at most once per `kind` per cooldown window — otherwise a
 * burst of identical failures (every scan, while the key stays broken) would spam the channel once per
 * scan. Inert until `SLACK_ALERT_WEBHOOK_URL` is set, same optional-config pattern as
 * `ANTHROPIC_API_KEY`. Best-effort throughout: a failed cooldown check or a failed post must never
 * change the response already decided for the caller.
 */
async function alertOpsOnce(kind: string, message: string): Promise<void> {
  const webhookUrl = Deno.env.get("SLACK_ALERT_WEBHOOK_URL");
  if (!webhookUrl) return;

  const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
  const cooldownStart = new Date(Date.now() - OPS_ALERT_COOLDOWN_MS).toISOString();
  const { count, error } = await supabase
    .from("ops_alerts")
    .select("kind", { count: "exact", head: true })
    .eq("kind", kind)
    .gt("sent_at", cooldownStart);
  if (error) {
    console.error(`extract-receipt: ops_alerts cooldown check failed: ${error.message}`);
    return; // can't confirm we're outside the cooldown, so don't risk spamming
  }
  if ((count ?? 0) > 0) return;

  try {
    await fetch(webhookUrl, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: message }),
    });
  } catch (e) {
    console.error(`extract-receipt: Slack alert failed: ${(e as Error).message}`);
  }
  await supabase.from("ops_alerts").insert({ kind });
}

/**
 * One Claude-vision pass over the receipt pages with the given tier. Returns the `record_receipt` tool
 * input (the structured draft) plus whether the response was cut off by the token ceiling. Throws on a
 * non-OK Anthropic response so the caller can relay it as a 502.
 *
 * `thinking` is set EXPLICITLY on every request rather than left to the model's default. That default is
 * not uniform and not stable across models: on claude-sonnet-5 an omitted `thinking` runs adaptive
 * thinking at effort high, while on the Opus 4.x line the same omission runs no thinking at all. Since
 * `max_tokens` bounds thinking and tool output together, inheriting the default is how a 2048-token
 * budget silently became a thinking budget and truncated the receipt JSON.
 */
async function extractWithModel(
  scan: Scan,
  tier: (typeof TIERS)[number] | typeof DRAFT_TIER,
  tool: typeof RECEIPT_TOOL | typeof ITEMS_TOOL,
): Promise<Pass> {
  const messages: unknown[] = [
    { role: "user", content: [...scan.pages.map(pageBlock), { type: "text", text: EXTRACT_PROMPT }] },
  ];

  const res = await fetch("https://api.anthropic.com/v1/messages", {
    method: "POST",
    headers: {
      "x-api-key": scan.apiKey,
      "anthropic-version": "2023-06-01",
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model: tier.model,
      max_tokens: tier.maxTokens,
      thinking: tier.thinking,
      output_config: { effort: tier.effort },
      tools: [tool],
      tool_choice: { type: "tool", name: tool.name },
      messages,
    }),
  });

  if (!res.ok) {
    const bodyText = await res.text();
    throw new AnthropicCallError(`anthropic ${res.status}: ${bodyText}`, res.status, classifyAnthropicFailure(res.status, bodyText));
  }
  const body = await res.json();
  const toolUse = (body.content ?? []).find((b: { type: string }) => b.type === "tool_use");
  return {
    receipt: toolUse ? normalizeReceipt(toolUse.input as RawReceipt) : null,
    truncated: body.stop_reason === "max_tokens",
    usage: {
      inputTokens: body.usage?.input_tokens ?? 0,
      outputTokens: body.usage?.output_tokens ?? 0,
    },
    rawInput: toolUse?.input ?? null,
  };
}

/** The quick read: one cheap pass. `raw` is the tool input verbatim (stored in the ledger), null if absent. */
async function summarizeWithModel(
  apiKey: string,
  pages: ReceiptPart[],
): Promise<{ raw: RawExpenseSummary | null; truncated: boolean; usage: { inputTokens: number; outputTokens: number } }> {
  const res = await fetch("https://api.anthropic.com/v1/messages", {
    method: "POST",
    headers: {
      "x-api-key": apiKey,
      "anthropic-version": "2023-06-01",
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model: SUMMARY_TIER.model,
      max_tokens: SUMMARY_TIER.maxTokens,
      thinking: SUMMARY_TIER.thinking,
      output_config: { effort: SUMMARY_TIER.effort },
      tools: [SUMMARY_TOOL],
      tool_choice: { type: "tool", name: SUMMARY_TOOL.name },
      messages: [{ role: "user", content: [...pages.map(pageBlock), { type: "text", text: SUMMARY_PROMPT }] }],
    }),
  });
  if (!res.ok) {
    const bodyText = await res.text();
    throw new AnthropicCallError(`anthropic ${res.status}: ${bodyText}`, res.status, classifyAnthropicFailure(res.status, bodyText));
  }
  const body = await res.json();
  const toolUse = (body.content ?? []).find((b: { type: string }) => b.type === "tool_use");
  return {
    raw: toolUse ? (toolUse.input as RawExpenseSummary) : null,
    truncated: body.stop_reason === "max_tokens",
    usage: { inputTokens: body.usage?.input_tokens ?? 0, outputTokens: body.usage?.output_tokens ?? 0 },
  };
}

/**
 * Logs a scan attempt that never reached the pre-call insert — today only the rate-limit rejection.
 * Written directly with `outcome` and `completed_at` already set, since there's no in-flight paid call
 * to complete later. Best-effort: a failure here must never change the response already decided above.
 */
/** Who a ledger row belongs to: exactly one of an app user or a web guest's session. */
type ScanPrincipal = { user_id: string } | { web_session_id: string };

async function logImmediateOutcome(
  client: SupabaseClient,
  principal: ScanPrincipal,
  groupId: string | null,
  pageCount: number,
  outcome: string,
): Promise<void> {
  const { error } = await client.from("receipt_scan_log").insert({
    ...principal,
    group_id: groupId,
    page_count: pageCount,
    outcome,
    completed_at: new Date().toISOString(),
  });
  if (error) console.error(`extract-receipt: failed to log ${outcome}: ${error.message}`);
}

function json(body: unknown, status: number): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}
