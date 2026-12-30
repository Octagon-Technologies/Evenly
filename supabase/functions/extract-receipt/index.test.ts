import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { beforeEach, test } from "node:test";
import { bothRequest, type FakeDb, fakeDb, loadHandler, readLines } from "./handlerHarness.ts";

const db: FakeDb = fakeDb();
const { handle, settled } = await loadHandler(fileURLToPath(new URL("./index.ts", import.meta.url)), db, "test-key");

const HAIKU = "claude-haiku-5-5";
const SONNET = "claude-sonnet-5";
const OPUS = "claude-opus-5";

const quick = {
  is_expense: true, source: "receipt", merchant_name: "Tavolo", expense_kind: "restaurant", total: "30.00",
  currency: "USD", printed_time: "20:05", printed_date: "2026-12-20",
};
/** A two-line receipt with a printed total of 30.00; [second] is what the read made of the second price. */
const bill = (second = "20.00") => ({
  is_receipt: true, currency: "USD",
  items: [{ label: "Soup", quantity: 1, line_total: "10.00" }, { label: "Pasta", quantity: 1, line_total: second }],
  summary: [{ label: "Total", kind: "total", amount: "30.00" }],
});

type Reply = { input?: unknown; after?: number; status?: number };
let replies: Record<string, Reply> = {};
let calls: Array<{ read: string; body: any }> = [];

/** Names a call by what it is for: the two Haiku reads differ only in their tool. */
const readOf = (body: any) => body.model === HAIKU ? (body.tools[0].name === "record_expense" ? "summary" : "draft") : body.model;

globalThis.fetch = (async (_url: string, init: { body: string }) => {
  const body = JSON.parse(init.body);
  const read = readOf(body);
  calls.push({ read, body });
  const reply = replies[read] ?? {};
  await new Promise((r) => setTimeout(r, reply.after ?? 0));
  if (reply.status) return new Response("overloaded", { status: reply.status });
  return new Response(JSON.stringify({
    stop_reason: "tool_use", usage: { input_tokens: 1000, output_tokens: 100 },
    content: [{ type: "tool_use", input: reply.input }],
  }));
}) as typeof fetch;

beforeEach(() => {
  Object.assign(db, fakeDb());
  calls = [];
  replies = {
    summary: { input: quick },
    draft: { input: bill(), after: 20 },
    [SONNET]: { input: bill(), after: 60 },
    [OPUS]: { input: bill(), after: 60 },
  };
});

const run = async () => {
  const lines: Array<{ part: string; status: number; body: any }> = [];
  await readLines(await handle(bothRequest(new Uint8Array([1, 2, 3]))), (l) => lines.push(l));
  await settled();
  return lines;
};
const ledger = () => db.updates.find((u) => u.table === "receipt_scan_log")!.row as any;

test("a first draft that adds up arrives before the itemized read, which has the last word", async () => {
  const lines = await run();
  assert.deepEqual(lines.map((l) => l.part), ["summary", "draft", "items"]);
  assert.equal(lines[1].body.verified, true);
  assert.deepEqual(lines[1].body.receipt, lines[2].body.receipt);
  assert.equal(ledger().raw_draft.first_draft_result, "confirmed");
});

test("one photo is checked, counted and logged once, with the cost of every read", async () => {
  await run();
  assert.equal(db.inserts.filter((i) => i.table === "receipt_scan_log").length, 1);
  assert.equal(db.updates.length, 1);
  assert.equal(ledger().input_tokens, 3000);
  // Haiku twice at $0.10/$0.50 and Sonnet once at $2/$10 per million.
  assert.equal(ledger().cost_micros, 2 * (100 + 50) + 2000 + 1000);
  assert.deepEqual(ledger().tiers_used, ["primary"]);
});

test("the header the itemized read no longer writes is filled in from the quick read", async () => {
  const { receipt } = (await run()).at(-1)!.body;
  assert.deepEqual(
    [receipt.merchant_name, receipt.venue_kind, receipt.printed_time, receipt.printed_date],
    ["Tavolo", "restaurant", "20:05", "2026-12-20"],
  );
  const asked = calls.find((c) => c.read === SONNET)!.body.tools[0].input_schema.properties;
  assert.deepEqual(Object.keys(asked), ["is_receipt", "currency", "items", "summary"]);
});

test("a first draft that does not add up is never shown", async () => {
  replies.draft = { input: bill("2.00"), after: 20 };
  assert.deepEqual((await run()).map((l) => l.part), ["summary", "items"]);
  assert.equal(ledger().raw_draft.first_draft_result, "not_shown");
});

test("a first draft the itemized read disagrees with is reported as changed", async () => {
  // Both add up to 30.00, but the lines are priced differently.
  replies[SONNET] = {
    input: { ...bill(), items: [{ label: "Soup", quantity: 1, line_total: "12.00" }, { label: "Pasta", quantity: 1, line_total: "18.00" }] },
    after: 60,
  };
  const lines = await run();
  assert.equal(lines.at(-1)!.body.receipt.items[0].line_total_subunits, 1200);
  assert.equal(ledger().raw_draft.first_draft_result, "changed");
});

test("when the stronger model is needed, the first read is shown unverified while it runs", async () => {
  replies.draft = { input: bill("2.00") };
  replies[SONNET] = { input: bill("2.00"), after: 20 };
  const lines = await run();
  assert.deepEqual(lines.map((l) => [l.part, l.body.verified]), [["summary", undefined], ["draft", false], ["items", true]]);
  assert.deepEqual(ledger().tiers_used, ["primary", "escalation"]);
});

test("a first draft that adds up is not replaced by an unverified one", async () => {
  replies[SONNET] = { input: bill("2.00"), after: 40 };
  const drafts = (await run()).filter((l) => l.part === "draft");
  assert.deepEqual(drafts.map((l) => l.body.verified), [true]);
});

test("a first draft slower than the itemized read is dropped", async () => {
  replies.draft = { input: bill(), after: 80 };
  replies[SONNET] = { input: bill(), after: 10 };
  assert.deepEqual((await run()).map((l) => l.part), ["summary", "items"]);
});

test("a failed quick read or first draft does not cost the itemized read", async () => {
  replies.summary = { status: 529 };
  replies.draft = { status: 529 };
  const lines = await run();
  assert.equal(lines.find((l) => l.part === "summary")!.status, 502);
  assert.equal(lines.at(-1)!.body.verified, true);
  assert.equal(lines.at(-1)!.body.receipt.merchant_name, null);
});

for (const [what, over, status] of [
  ["a signed-out caller", { userId: null }, 401],
  ["someone outside the group", { isMember: false }, 403],
  ["a caller over the hourly limit", { scansThisHour: 20 }, 429],
] as const) {
  test(`${what} is refused before any paid call`, async () => {
    Object.assign(db, over);
    const res = await handle(bothRequest(new Uint8Array([1])));
    assert.equal(res.status, status);
    assert.equal(calls.length, 0);
  });
}

test("a request for the items alone still gets the plain reply, with its own header", async () => {
  replies[SONNET] = { input: { ...bill(), merchant_name: "Tavolo", venue_kind: "restaurant" } };
  const req = new Request("http://x", {
    method: "POST", headers: { Authorization: "Bearer user" },
    body: JSON.stringify({ groupId: "g1", files: [{ data: "AQ==", mediaType: "image/jpeg" }] }),
  });
  const body = await (await handle(req)).json();
  await settled();
  assert.equal(body.receipt.merchant_name, "Tavolo");
  assert.equal(body.scanId, "scan-1");
  assert.deepEqual(calls.map((c) => c.read), [SONNET]);
  assert.ok("merchant_name" in calls[0].body.tools[0].input_schema.properties);
});

test("a count left in front of every draft name is dropped, and a name's own number is not", async () => {
  const named = (a: string, b: string) => ({
    ...bill(), items: [{ label: a, quantity: 1, line_total: "10.00" }, { label: b, quantity: 2, line_total: "20.00" }],
  });
  const labels = async () => (await run()).find((l) => l.part === "draft")!.body.receipt.items.map((i: any) => i.label);
  replies.draft.input = named("1 Soup", "2 x Pasta");
  assert.deepEqual(await labels(), ["Soup", "Pasta"]);
  replies.draft.input = named("1 Soup", "3 in 1 Shawarma");
  assert.deepEqual(await labels(), ["1 Soup", "3 in 1 Shawarma"]);
});
