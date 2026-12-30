// Runs the real handler in `index.ts` under Node, with the database stubbed, for `index.test.ts` and the lab's
// before/after benchmark. The AI call goes through the global `fetch`, which the caller decides: a fake for the
// tests, the real one for the benchmark. Not deployed: nothing the function imports reaches this file.

import { register } from "node:module";
import { pathToFileURL } from "node:url";

/** What the stubbed database answers, and every write it received. */
export interface FakeDb {
  userId: string | null;
  isMember: boolean;
  scansThisHour: number;
  escalationsToday: number;
  inserts: Array<{ table: string; row: Record<string, unknown> }>;
  updates: Array<{ table: string; row: Record<string, unknown> }>;
}

export function fakeDb(over: Partial<FakeDb> = {}): FakeDb {
  return { userId: "u1", isMember: true, scansThisHour: 0, escalationsToday: 0, inserts: [], updates: [], ...over };
}

const CLIENT_URL = "https://esm.sh/@supabase/supabase-js@2";
const CLIENT_STUB = `export const createClient = (...a) => globalThis.__fakeSupabase(...a);`;

/** Enough of the client's chained query for this function: every filter returns itself, awaiting it answers. */
function client(db: FakeDb) {
  const query = (table: string) => {
    const answer = () => {
      if (table === "members") return { data: db.isMember ? { id: "m1" } : null, error: null };
      if (table === "receipt_opus_escalations") return { count: db.escalationsToday, error: null };
      return { data: { id: "scan-1" }, count: db.scansThisHour, error: null };
    };
    const q: Record<string, unknown> = { then: (ok: (v: unknown) => unknown) => Promise.resolve(answer()).then(ok) };
    for (const step of ["select", "eq", "gt", "or", "not", "single", "maybeSingle"]) q[step] = () => q;
    q.insert = (row: Record<string, unknown>) => (db.inserts.push({ table, row }), q);
    q.update = (row: Record<string, unknown>) => (db.updates.push({ table, row }), q);
    return q;
  };
  return { from: query, auth: { getUser: async () => ({ data: { user: db.userId ? { id: db.userId } : null } }) } };
}

export interface Handler {
  handle: (req: Request) => Promise<Response>;
  /** Resolves when the work the function left running after its reply is done. */
  settled: () => Promise<void>;
}

/** Loads the handler from [indexPath], so an older copy of the function can be run the same way. */
export async function loadHandler(indexPath: string, db: FakeDb, apiKey: string): Promise<Handler> {
  register(
    "data:text/javascript," + encodeURIComponent(`
      export async function resolve(s, c, next) { return s === ${JSON.stringify(CLIENT_URL)} ? { url: s, shortCircuit: true } : next(s, c); }
      export async function load(u, c, next) {
        return u === ${JSON.stringify(CLIENT_URL)} ? { format: "module", source: ${JSON.stringify(CLIENT_STUB)}, shortCircuit: true } : next(u, c);
      }`),
  );
  const background: Promise<unknown>[] = [];
  let handle: Handler["handle"] | null = null;
  Object.assign(globalThis, {
    __fakeSupabase: () => client(db),
    EdgeRuntime: { waitUntil: (p: Promise<unknown>) => background.push(p) },
    Deno: {
      env: { get: (name: string) => name === "ANTHROPIC_API_KEY" ? apiKey : name.startsWith("SUPABASE_") ? "stub" : undefined },
      serve: (h: Handler["handle"]) => (handle = h),
    },
  });
  await import(pathToFileURL(indexPath).href);
  return { handle: handle!, settled: async () => void await Promise.all(background) };
}

/** The app's request: one multipart upload asking for both reads. */
export function bothRequest(photo: Uint8Array, mode: string | null = "both"): Request {
  const form = new FormData();
  form.append("groupId", "g1");
  if (mode) form.append("mode", mode);
  form.append("files", new Blob([photo], { type: "image/jpeg" }), "page0");
  return new Request("http://localhost/extract-receipt", { method: "POST", body: form, headers: { Authorization: "Bearer user" } });
}

/** Reads a streamed reply line by line, noting when each arrived. */
export async function readLines(res: Response, onLine: (line: { part: string; status: number; body: Record<string, any> }) => void) {
  let text = "";
  const decoder = new TextDecoder();
  for await (const chunk of res.body as unknown as AsyncIterable<Uint8Array>) {
    text += decoder.decode(chunk, { stream: true });
    for (let end; (end = text.indexOf("\n")) >= 0; text = text.slice(end + 1)) onLine(JSON.parse(text.slice(0, end)));
  }
}
