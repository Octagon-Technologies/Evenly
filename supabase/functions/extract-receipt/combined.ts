// One upload, two reads. The app wants the quick summary and the itemized read of the same photo, and used to
// send the photo twice at the same time, which on a phone's uplink was most of the wait. `mode: "both"` takes
// it once and streams each answer back as its own line the moment it is ready. No `Deno.*` here: Node tests it.

/** The fields of a multipart scan request, in the shape the JSON body has. */
export interface UploadedScan {
  files: Array<{ data: string; mediaType: string }>;
  groupId: string | null;
  mode?: "summary" | "both";
}

/**
 * Reads `multipart/form-data`: raw `files` parts plus `groupId` and `mode`. Base64 in JSON makes a photo a third
 * bigger on the wire, so the encoding the model needs is done here instead of on the phone. Deliberately has no
 * way to name a web guest: only the JSON body from `web-claim` can.
 */
export async function readUpload(req: Request): Promise<UploadedScan> {
  const form = await req.formData();
  const files = form.getAll("files").filter((f): f is File => typeof f !== "string");
  const mode = form.get("mode");
  const groupId = form.get("groupId");
  return {
    files: await Promise.all(files.map(async (f) => ({
      data: b64encode(new Uint8Array(await f.arrayBuffer())),
      mediaType: f.type || "image/jpeg",
    }))),
    groupId: typeof groupId === "string" && groupId ? groupId : null,
    mode: mode === "both" || mode === "summary" ? mode : undefined,
  };
}

/** In chunks: one `fromCharCode` per byte builds a megabyte string a character at a time. */
export function b64encode(bytes: Uint8Array): string {
  const CHUNK = 0x8000;
  let bin = "";
  for (let i = 0; i < bytes.length; i += CHUNK) bin += String.fromCharCode(...bytes.subarray(i, i + CHUNK));
  return btoa(bin);
}

export type Part = "summary" | "items";

/** One line of the reply: the status and body that read would have returned as its own request. */
export interface PartLine {
  part: Part;
  status: number;
  body: unknown;
}

/** Newline-delimited JSON, one [PartLine] per read, in the order the reads finish. */
export function streamParts(reads: Record<Part, () => Promise<Response>>): Response {
  const encoder = new TextEncoder();
  let open = true;
  const stream = new ReadableStream<Uint8Array>({
    async start(controller) {
      await Promise.all((Object.keys(reads) as Part[]).map(async (part) => {
        let line: PartLine;
        try {
          const res = await reads[part]();
          line = { part, status: res.status, body: await res.json() };
        } catch (e) {
          console.error(`extract-receipt: ${part} read threw: ${(e as Error).message}`);
          line = { part, status: 500, body: { error: "scan failed" } };
        }
        // The app hangs up once the summary says there is nothing to itemize.
        if (open) controller.enqueue(encoder.encode(JSON.stringify(line) + "\n"));
      }));
      if (open) controller.close();
    },
    cancel() {
      open = false;
    },
  });
  return new Response(stream, {
    status: 200,
    // no-transform: a proxy that compresses would hold the summary back until the items are done.
    headers: { "Content-Type": "application/x-ndjson", "Cache-Control": "no-store, no-transform" },
  });
}
