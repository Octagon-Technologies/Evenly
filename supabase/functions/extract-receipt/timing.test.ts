// node --experimental-strip-types --test supabase/functions/extract-receipt/timing.test.ts
//
// Pins the PostHog property names the latency insights are built on: renaming one silently empties a chart.
import { test } from "node:test";
import assert from "node:assert/strict";
import { ScanTiming } from "./timing.ts";

function clock(start: number) {
  let t = start;
  return { now: () => t, advance: (ms: number) => (t += ms) };
}

test("an escalated scan reports each attempt's latency and when the second model started", async () => {
  const c = clock(1_000);
  const timing = new ScanTiming(1_000, c.now);
  c.advance(200); // auth, rate limit, ledger insert
  await timing.time("primary", "claude-sonnet-5", "first", async () => c.advance(4_000));
  await timing.time("primary", "claude-sonnet-5", "verify", async () => c.advance(3_000));
  timing.handoff("unreconciled");
  c.advance(100); // breaker check
  await timing.time("escalation", "claude-opus-5", "first", async () => c.advance(7_000));

  const p = timing.properties();
  assert.equal(p.primary_latency_ms, 4_000);
  assert.equal(p.primary_verify_latency_ms, 3_000);
  assert.equal(p.escalation_latency_ms, 7_000);
  assert.equal(p.escalation_started_after_ms, 7_300);
  assert.equal(p.escalation_reason, "unreconciled");
  assert.equal(p.escalated, true);
  assert.equal(p.model_time_ms, 14_000);
  assert.equal((p.attempts as unknown[]).length, 3);
});

test("a first-try scan is not marked escalated and carries no escalation keys", async () => {
  const c = clock(0);
  const timing = new ScanTiming(0, c.now);
  await timing.time("primary", "claude-sonnet-5", "first", async () => c.advance(3_500));

  const p = timing.properties();
  assert.equal(p.primary_latency_ms, 3_500);
  assert.equal(p.escalated, false);
  assert.equal("escalation_started_after_ms" in p, false);
  assert.equal("escalation_latency_ms" in p, false);
});

test("a call that throws is still timed, marked not ok, and the error propagates", async () => {
  const c = clock(0);
  const timing = new ScanTiming(0, c.now);
  await assert.rejects(
    timing.time("primary", "claude-sonnet-5", "first", async () => {
      c.advance(900);
      throw new Error("529 overloaded");
    }),
  );
  timing.handoff("error");
  timing.handoff("unreconciled"); // a later reason must not overwrite the first
  await timing.time("escalation", "claude-opus-5", "first", async () => c.advance(8_000));

  const p = timing.properties();
  const attempts = p.attempts as { ok: boolean; latency_ms: number }[];
  assert.equal(attempts[0].ok, false);
  assert.equal(attempts[0].latency_ms, 900);
  assert.equal(p.escalation_reason, "error");
  assert.equal(p.escalation_started_after_ms, 900);
});
