import { notes, setKey } from "./account";
import { api, ApiError, headers, server, toError, uuid } from "./api";
import * as db from "./db";
import type { Prepared } from "./media";
import { fetchPreview } from "./platform";
import { store } from "./store.svelte";
import { onlyLink } from "./text";
import type { FileInfo, Me, Message, Op, WireMessage } from "./types";
import { sendFile } from "./upload";

/** The server sends a heartbeat every 15 s. Longer silence means the connection is dead. */
const SILENCE = 25_000;
/** Bigger files are uploaded from the original instead of being copied into browser storage first. */
const COPY_LIMIT = 200 * 1024 * 1024;

let cursor = 0;
let running = false;
let stream: AbortController | undefined;
let lastByte = 0;
const waiting = new Set<() => void>();
const uploads = new Map<string, db.Upload>();
const aborts = new Map<string, AbortController>();

/** Sleeps, but wakes early when the network or the app comes back. */
const pause = (ms: number) =>
  new Promise<void>((resolve) => {
    const done = () => {
      clearTimeout(timer);
      waiting.delete(done);
      resolve();
    };
    const timer = setTimeout(done, ms);
    waiting.add(done);
  });
const wake = () => [...waiting].forEach((w) => w());
const backoff = (attempt: number) => Math.min(30_000, 500 * 2 ** attempt) * (0.75 + Math.random() / 2);

/* ---------- Receiving ---------- */

export async function start(me: Me) {
  store.me = me;
  running = true;
  // Without this, a browser that needs space may delete the key and the notes, and ask for the password again.
  // Firefox would show a question, and it hardly ever deletes anything.
  if (!/Firefox/.test(navigator.userAgent)) void navigator.storage?.persist?.().catch(() => {});
  cursor = (await db.getMeta<number>("cursor")) ?? 0;
  pump("text");
  pump("upload");
  void follow();
}

async function follow() {
  for (let attempt = 0; running; attempt++) {
    try {
      if (!cursor) await firstLoad();
      void backfill().then(addOldPreviews);
      stream = new AbortController();
      lastByte = Date.now();
      const res = await fetch(`${server.url}/api/events?since=${cursor}`, {
        headers: headers(),
        signal: stream.signal,
        cache: "no-store",
      });
      if (!res.ok) throw await toError(res);
      const reader = res.body!.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = "";
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        lastByte = Date.now();
        buffer += value;
        const events = buffer.split("\n\n");
        buffer = events.pop()!;
        for (const e of events) {
          if (!e.startsWith("data: ")) continue;
          receive(JSON.parse(e.slice(6)));
          attempt = 0;
          if (!store.online) {
            store.online = true;
            wake(); // the outbox may be waiting for the server to come back
          }
        }
      }
    } catch (e) {
      if (signedOut(e)) return;
    }
    if (!running) return;
    // Reconnecting on purpose (app resumed) is immediate and doesn't flash "Connecting".
    if (stream?.signal.reason === "resume") {
      attempt = -1;
      continue;
    }
    store.online = false;
    await pause(backoff(attempt));
  }
}

function open({ data, ...m }: WireMessage): Message {
  if (!data) return { ...m, body: "", files: [] };
  try {
    return { ...m, ...notes!.open(m.id, data) };
  } catch {
    return { ...m, body: "This note can't be decrypted.", files: [] };
  }
}

function receive(batch: { messages: WireMessage[]; cursor: number; reset: boolean }) {
  if (batch.reset) {
    // The server's database is older than ours (restored from a backup). Unsent changes are kept.
    cursor = 0;
    store.reset();
    void db.clear(["messages", "meta"]);
    return;
  }
  cursor = batch.cursor;
  const messages = batch.messages.map(open);
  store.merge(messages);
  // Messages and cursor are stored together: the cursor never points past something we don't have.
  if (messages.length) void db.saveMessages(messages, { cursor });
  addPreviews(messages);
}

/** After this long, a page that can't be reached is left as a plain link. */
const GIVE_UP = 7 * 24 * 3600_000;
const tried = new Set<string>();
let previews = Promise.resolve();

/**
 * The sender only marks a single link. The first device that can open pages adds the title, for all the others too.
 * An unreachable page is tried again when the app is opened the next time.
 */
function addPreviews(messages: Message[]) {
  for (const m of messages) {
    const url = onlyLink(m.body);
    const version = `${m.id} ${m.seq}`;
    if (!fetchPreview || !url || !m.preview || m.preview.title || tried.has(version)) continue;
    tried.add(version);
    previews = previews.then(() => addPreview(m, url)).catch(() => {});
  }
}

async function addPreview(m: Message, url: string) {
  const mine = notes!;
  const preview = await fetchPreview!(url).catch((e) => {
    if (Date.now() - (m.edited_at ?? m.created_at) < GIVE_UP) throw e;
    return null;
  });
  // The server ignores it if the note has changed in the meantime. The result arrives through the stream.
  await api("PATCH", `/api/messages/${m.id}`, { data: mine.seal(m.id, { body: m.body, files: m.files, preview }), seq: m.seq });
}

/** Links that arrived with the history, or whose page couldn't be reached the last time. */
let checkedOld = false;
async function addOldPreviews() {
  if (!fetchPreview || checkedOld || !store.complete) return;
  checkedOld = true;
  addPreviews((await db.allMessages()) ?? []);
}

/** Where backfill() continues if the browser refuses storage. */
let oldest: number | undefined;

/** A new device shows the latest messages at once. Everything older follows in backfill(). */
async function firstLoad() {
  const page = await api<{ messages: WireMessage[]; cursor: number; more: boolean }>("GET", "/api/messages");
  const messages = page.messages.map(open);
  store.merge(messages);
  store.atStart = store.complete = !page.more;
  oldest = page.messages.at(-1)?.created_at;
  await db.saveMessages(messages, { cursor: page.cursor, complete: !page.more, oldest });
  cursor = page.cursor;
}

let backfilling = false;
async function backfill() {
  if (backfilling || store.complete) return;
  backfilling = true;
  try {
    let before = (await db.getMeta<number>("oldest")) ?? oldest;
    while (running && before && !store.complete) {
      const page: { messages: WireMessage[]; more: boolean } = await api("GET", `/api/messages?before=${before}`);
      oldest = before = page.messages.at(-1)?.created_at ?? before;
      const messages = page.messages.map(open);
      if (!(await db.saveMessages(messages, { oldest: before, complete: !page.more }))) store.merge(messages, true);
      store.atStart = false; // more to scroll to
      store.complete = !page.more;
    }
  } catch (e) {
    signedOut(e); // otherwise the next connection continues from `oldest`
  } finally {
    backfilling = false;
  }
}

/** Drops the current connection without trusting it, and catches up on a new one. */
export function resume() {
  if (!running) return;
  stream?.abort("resume");
  wake();
}

let hiddenAt = 0;
document.addEventListener("visibilitychange", () => {
  if (document.hidden) {
    hiddenAt = Date.now();
    store.writeSnapshot();
  } else if (Date.now() - hiddenAt > 1000) resume();
});
addEventListener("pageshow", (e) => e.persisted && resume());
addEventListener("online", resume);
setInterval(() => running && Date.now() - lastByte > SILENCE && stream?.abort("silence"), 5000);

/** Called when the server no longer knows this device. */
let onSignedOut = () => {};
export const setSignedOutHandler = (f: () => void) => (onSignedOut = f);
function signedOut(e: unknown) {
  if (!(e instanceof ApiError && e.status === 401)) return false;
  running = false;
  store.online = false;
  onSignedOut();
  return true;
}

export async function stop() {
  running = checkedOld = false;
  stream?.abort("stop");
  for (const a of aborts.values()) a.abort();
  wake();
  store.me = null;
  setKey("");
  store.outbox = [];
  store.reset();
  await db.clear();
  if ("caches" in window) for (const k of await caches.keys()) if (k.startsWith("media")) await caches.delete(k);
}

/* ---------- Sending ---------- */

let lastN = 0;
function enqueue(op: Omit<Op, "n" | "created_at">) {
  lastN = Math.max(lastN + 1, Date.now() * 1000 + Math.floor(Math.random() * 1000));
  const full: Op = { ...op, n: lastN, created_at: Date.now() };
  store.fresh.add(full.n);
  store.outbox = [...store.outbox, full];
  store.snapshot();
  void db.putOp(full);
  pump(full.lane);
}

function dequeue(ops: Op[]) {
  const gone = new Set(ops.map((o) => o.n));
  store.outbox = store.outbox.filter((o) => !gone.has(o.n));
  for (const f of ops.flatMap((o) => o.files)) {
    uploads.delete(f.id);
    delete store.progress[f.id];
  }
  store.snapshot();
  void db.removeOps(ops);
}

export function send(body: string, prepared: Prepared[] = []) {
  const files: FileInfo[] = prepared.map(({ file, thumb, info }) => {
    uploads.set(info.id, { file, thumb });
    if (file.size <= COPY_LIMIT) void db.putUpload(info.id, { file, thumb });
    return info;
  });
  if (!body && !files.length) return;
  enqueue({ kind: "create", id: uuid(), body, files, lane: files.length ? "upload" : "text" });
}

export function edit(id: string, body: string) {
  // A change to a message that is still being sent has to wait for it, in the same lane.
  enqueue({ kind: "edit", id, body, files: [], lane: store.pending(id)?.lane ?? "text" });
}

export function remove(id: string) {
  aborts.get(id)?.abort();
  dequeue(store.outbox.filter((o) => o.id === id));
  // Sent even if the message never left this device: the request may already have been on its way.
  enqueue({ kind: "delete", id, body: "", files: [], lane: "text" });
}

export function retry(id: string) {
  store.outbox = store.outbox.map((o) => (o.id === id ? { ...o, error: undefined } : o));
  for (const o of store.outbox) if (o.id === id) void db.putOp(o);
  pump("text");
  pump("upload");
}

/** The original of a file that is not on the server yet. */
export const localFile = (id: string) => uploads.get(id) ?? db.getUpload(id);

const busy = new Set<Op["lane"]>();
async function pump(lane: Op["lane"]) {
  if (busy.has(lane) || !running) return;
  busy.add(lane);
  try {
    for (let attempt = 0; running; ) {
      const op = store.outbox.find((o) => o.lane === lane && !store.outbox.some((x) => x.id === o.id && x.error));
      if (!op) return;
      const abort = new AbortController();
      aborts.set(op.id, abort);
      try {
        await deliver(op, abort.signal);
        dequeue([op]);
        attempt = 0;
      } catch (e) {
        if (abort.signal.aborted) continue; // deleted while sending
        if (signedOut(e)) return;
        // Anything but a clear refusal by the server is worth repeating. Repeats are harmless.
        const refused = e instanceof ApiError && ([400, 403, 404, 413, 507].includes(e.status) || e.status === 410);
        if (!refused) await pause(backoff(attempt++));
        else if (op.kind !== "create") dequeue([op]);
        else fail(op, e.message);
      } finally {
        aborts.delete(op.id);
      }
    }
  } finally {
    busy.delete(lane);
  }
}

function fail(op: Op, error: string) {
  const failed = { ...op, error };
  store.outbox = store.outbox.map((o) => (o.n === op.n ? failed : o));
  void db.putOp(failed);
}

async function deliver(op: Op, signal: AbortSignal) {
  const path = `/api/messages/${op.id}`;
  if (op.kind === "delete") {
    await api("DELETE", path);
    // The tombstone arrives through the stream. Hide the message now, so it can't flash up in between.
    store.messages = store.messages.filter((m) => m.id !== op.id);
    return;
  }
  let files = op.files;
  if (op.kind === "edit") {
    // The files are encrypted together with the text, so they have to be sent again.
    const m = store.messages.find((m) => m.id === op.id) ?? (await db.getMessage(op.id));
    if (!m) throw new ApiError(404, "This note no longer exists.");
    if (m.files.some((f) => !f.key)) throw new Error("The server is still encrypting this note from version 0.1");
    files = m.files;
  } else for (const f of files) {
    const upload = await localFile(f.id);
    if (!upload) throw new ApiError(410, "The app was closed before this file was sent. Please add it again.");
    await sendFile(f, upload, signal, (part) => (store.progress[f.id] = part));
  }
  // The file is up. Notes written before it go first, so they stay above it, unless they are stuck.
  const earlier = () => op.lane === "upload" && store.outbox.some((o) => o.lane === "text" && o.n < op.n && !o.error);
  for (let i = 0; i < 100 && earlier() && !signal.aborted; i++) await new Promise((r) => setTimeout(r, 100));
  signal.throwIfAborted();
  const preview = !files.length && onlyLink(op.body) ? { title: "", description: "" } : null;
  const data = notes!.seal(op.id, { body: op.body, files, preview });
  const saved = open(
    op.kind === "edit"
      ? await api<WireMessage>("PATCH", path, { data })
      : await api<WireMessage>("PUT", path, { data, files: files.map((f) => f.id) }),
  );
  // Merged before the operation leaves the outbox, so the bubble never disappears for a frame.
  store.merge([saved]);
  await db.saveMessages([saved]);
}
