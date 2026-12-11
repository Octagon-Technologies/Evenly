// Per-attempt timing for one scan, flattened into PostHog properties on `scan_model_completed`.
//
// The flat `*_ms` keys exist because PostHog insights aggregate top-level numeric properties directly
// (p50/p90 of `primary_latency_ms`), but cannot aggregate inside an array. `attempts` keeps the full
// sequence for reading a single scan.

/** "first" is a tier's initial read; "verify" is the re-read it gets when its sum misses the printed total. */
export type AttemptPhase = "first" | "verify";

/** Why a tier did not end the scan, so a slow escalation can be traced to the primary's failure mode. */
export type HandoffReason = "unreconciled" | "truncated" | "no_output" | "error";

export interface Attempt {
  tier: string;
  model: string;
  phase: AttemptPhase;
  /** When the call started, relative to the scan's start. */
  start_ms: number;
  latency_ms: number;
  ok: boolean;
}

export class ScanTiming {
  private readonly attempts: Attempt[] = [];
  private handoffReason: HandoffReason | null = null;

  private readonly scanStartedAt: number;
  private readonly now: () => number;

  // Plain fields rather than parameter properties: the test runner strips types and rejects those.
  constructor(scanStartedAt: number, now: () => number = Date.now) {
    this.scanStartedAt = scanStartedAt;
    this.now = now;
  }

  /** Times one model call; the attempt is recorded whether the call returns or throws. */
  async time<T>(tier: string, model: string, phase: AttemptPhase, call: () => Promise<T>): Promise<T> {
    const startedAt = this.now();
    let ok = false;
    try {
      const result = await call();
      ok = true;
      return result;
    } finally {
      this.attempts.push({
        tier,
        model,
        phase,
        start_ms: startedAt - this.scanStartedAt,
        latency_ms: this.now() - startedAt,
        ok,
      });
    }
  }

  /** Records why the first tier handed off. Only the first reason is kept: it is the one that cost the wait. */
  handoff(reason: HandoffReason): void {
    this.handoffReason ??= reason;
  }

  properties(): Record<string, unknown> {
    const props: Record<string, unknown> = { attempts: this.attempts };
    for (const a of this.attempts) {
      const key = a.phase === "first" ? `${a.tier}_latency_ms` : `${a.tier}_verify_latency_ms`;
      props[key] ??= a.latency_ms;
    }
    const escalation = this.attempts.find((a) => a.tier === "escalation" && a.phase === "first");
    props.escalated = escalation !== undefined;
    if (escalation) {
      // The wait before the second model even started: primary read + its verify turn + our own overhead.
      props.escalation_started_after_ms = escalation.start_ms;
      props.escalation_reason = this.handoffReason;
    }
    props.model_time_ms = this.attempts.reduce((sum, a) => sum + a.latency_ms, 0);
    return props;
  }
}
