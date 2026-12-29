import assert from "node:assert/strict";
import { test } from "node:test";
import { b64encode, type PartLine, readUpload, streamParts } from "./combined.ts";

const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
const lines = async (res: Response): Promise<PartLine[]> =>
  (await res.text()).trim().split("\n").map((l) => JSON.parse(l));

test("the summary is delivered while the items are still being read", async () => {
  let finishItems = (_: Response) => {};
  const items = new Promise<Response>((resolve) => (finishItems = resolve));
  const reader = streamParts({ summary: async () => reply({ summary: 1 }), items: () => items }).body!.getReader();
  const first = JSON.parse(new TextDecoder().decode((await reader.read()).value));
  assert.deepEqual(first, { part: "summary", status: 200, body: { summary: 1 } });
  finishItems(reply({ receipt: 1 }));
  const second = JSON.parse(new TextDecoder().decode((await reader.read()).value));
  assert.equal(second.part, "items");
  assert.equal((await reader.read()).done, true);
});

test("each read keeps its own status, and one throwing does not lose the other", async () => {
  const got = await lines(streamParts({
    summary: async () => reply({ error: "slow down" }, 429),
    items: async () => { throw new Error("boom"); },
  }));
  assert.equal(got.find((l) => l.part === "summary")?.status, 429);
  assert.equal(got.find((l) => l.part === "items")?.status, 500);
});

test("hanging up early does not throw when the slower read finishes", async () => {
  let finishItems = (_: Response) => {};
  const items = new Promise<Response>((resolve) => (finishItems = resolve));
  const reader = streamParts({ summary: async () => reply({}), items: () => items }).body!.getReader();
  await reader.read();
  await reader.cancel();
  finishItems(reply({}));
  await new Promise((r) => setTimeout(r, 0));
});

test("a raw upload becomes the same request the JSON body makes", async () => {
  const bytes = Uint8Array.from({ length: 100_000 }, (_, i) => i % 256);
  const form = new FormData();
  form.append("groupId", "g");
  form.append("mode", "both");
  form.append("webGuest", "ignored");
  form.append("files", new Blob([bytes], { type: "image/jpeg" }), "page0");
  form.append("files", new Blob([bytes.slice(0, 5)], { type: "application/pdf" }), "page1");
  const got = await readUpload(new Request("http://x", { method: "POST", body: form }));
  assert.deepEqual(Object.keys(got).sort(), ["files", "groupId", "mode"]);
  assert.equal(got.groupId, "g");
  assert.equal(got.mode, "both");
  assert.deepEqual(got.files.map((f) => f.mediaType), ["image/jpeg", "application/pdf"]);
  assert.equal(got.files[0].data, Buffer.from(bytes).toString("base64"));
  assert.equal(b64encode(new Uint8Array()), "");
});
