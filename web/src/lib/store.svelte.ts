import { newKey } from "./crypto";
import * as db from "./db";
import type { Me, Message, Op } from "./types";

const PAGE = 100;

/** What the screen shows. `messages` is a window over the local database that grows as you scroll up. */
class Store {
  me = $state.raw<Me | null>(null);
  messages = $state.raw<Message[]>([]);
  outbox = $state.raw<Op[]>([]);
  /** Fraction uploaded, by file id. */
  progress = $state<Record<string, number>>({});
  online = $state(false);
  /** All of the account's history is on this device. */
  complete = $state(false);
  /** The oldest local message is in the window. */
  atStart = $state(false);

  private ops = $derived(Map.groupBy ? Map.groupBy(this.outbox, (o) => o.id) : groupBy(this.outbox));

  /** Server state with this device's unsent changes on top, so the UI never waits for the network. */
  visible = $derived(this.overlay(this.messages));

  private overlay(messages: Message[]) {
    const known = new Set<string>();
    const list: Message[] = [];
    for (const m of messages) {
      known.add(m.id);
      const ops = this.ops.get(m.id);
      if (!ops) list.push(m);
      else if (!ops.some((o) => o.kind === "delete")) {
        const edit = ops.findLast((o) => o.kind === "edit");
        list.push(edit ? { ...m, body: edit.body, edited_at: edit.created_at, preview: null } : m);
      }
    }
    for (const o of this.outbox) {
      if (o.kind !== "create" || known.has(o.id)) continue;
      const body = this.ops.get(o.id)!.findLast((x) => x.kind !== "delete")!.body;
      list.push({ id: o.id, body, created_at: o.created_at, edited_at: null, deleted: false, files: o.files });
    }
    return list;
  }

  /** Every note on this device, oldest first, also the ones that aren't in the window. */
  async all() {
    const byId = new Map(((await db.allMessages()) ?? []).map((m) => [m.id, m]));
    for (const m of this.messages) byId.set(m.id, m);
    return this.overlay([...byId.values()].filter((m) => !m.deleted)).sort((a, b) => a.created_at - b.created_at);
  }

  pending(id: string): Op | undefined {
    return this.ops.get(id)?.[0];
  }

  /** Reads the snapshot synchronously, so the first frame already shows the latest messages. */
  boot() {
    try {
      const snap = JSON.parse(localStorage.getItem("snapshot") ?? "null");
      if (snap) ({ me: this.me, messages: this.messages, outbox: this.outbox } = snap);
    } catch {
      localStorage.removeItem("snapshot");
    }
  }

  async load() {
    const [messages, ops, complete] = await Promise.all([
      db.messagesBefore(Infinity, PAGE),
      db.allOps(),
      db.getMeta<boolean>("complete"),
    ]);
    // Files waiting since version 0.1 have no key yet. It has to stay the same for an upload to continue.
    for (const o of ops) {
      if (o.files.every((f) => f.key)) continue;
      for (const f of o.files) f.key ||= newKey();
      void db.putOp(o);
    }
    // Anything typed while the database was opening is already in memory. Keep it.
    const stored = new Set(ops.map((o) => o.n));
    this.outbox = [...ops, ...this.outbox.filter((o) => !stored.has(o.n) && o.n > (ops.at(-1)?.n ?? 0) && this.fresh.has(o.n))];
    if (messages.length) this.messages = messages;
    this.complete = complete ?? false;
    this.atStart = messages.length < PAGE;
  }
  /** Ops added since the page opened. */
  fresh = new Set<number>();

  async loadOlder(until?: number) {
    const oldest = this.messages[0];
    if (!oldest || this.atStart) return;
    const older = await db.messagesBefore(oldest.created_at, PAGE, until);
    if (this.messages[0] !== oldest) return;
    this.messages = [...older, ...this.messages];
    if (older.length < PAGE) this.atStart = true;
  }

  /** Applies what the server sent. `keep` also keeps what is older than the window, when it couldn't be stored. */
  merge(incoming: Message[], keep = false) {
    if (!incoming.length) return;
    const byId = new Map(this.messages.map((m) => [m.id, m]));
    const oldest = this.atStart ? -Infinity : (this.messages[0]?.created_at ?? -Infinity);
    for (const m of incoming) {
      const have = byId.get(m.id);
      if (have && have.seq! >= m.seq!) continue;
      if (m.deleted) byId.delete(m.id);
      else if (have || keep || m.created_at > oldest) byId.set(m.id, m);
      // Older than the window: it is in the database and shows up when scrolled to.
    }
    this.messages = [...byId.values()].sort((a, b) => a.created_at - b.created_at);
    this.snapshot();
  }

  private timer = 0;
  snapshot() {
    clearTimeout(this.timer);
    this.timer = window.setTimeout(() => this.writeSnapshot(), 200);
  }
  writeSnapshot() {
    if (!this.me) return;
    const messages: Message[] = [];
    let size = 0;
    for (const m of this.messages.slice(-40).reverse()) {
      size += m.body.length;
      if (size > 200_000) break;
      messages.unshift(m);
    }
    try {
      localStorage.setItem("snapshot", JSON.stringify({ me: this.me, messages, outbox: this.outbox }));
    } catch {
      localStorage.removeItem("snapshot"); // storage full: the next start reads IndexedDB instead
    }
  }

  reset() {
    this.messages = [];
    this.complete = this.atStart = false;
    localStorage.removeItem("snapshot");
  }
}

function groupBy(ops: Op[]) {
  const map = new Map<string, Op[]>();
  for (const o of ops) map.set(o.id, [...(map.get(o.id) ?? []), o]);
  return map;
}

export const store = new Store();
