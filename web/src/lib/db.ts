import type { Message, Op } from "./types";

/**
 * This device's copy of everything, in IndexedDB. If the browser refuses storage (some private modes),
 * every call quietly does nothing and the app works from memory.
 */
const opened: Promise<IDBDatabase | null> = new Promise((resolve) => {
  try {
    const req = indexedDB.open("notegram", 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      db.createObjectStore("messages", { keyPath: "id" }).createIndex("created_at", "created_at");
      db.createObjectStore("outbox", { keyPath: "n" });
      db.createObjectStore("uploads"); // file id -> { file, thumb }
      db.createObjectStore("meta");
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = req.onblocked = () => resolve(null);
  } catch {
    resolve(null);
  }
});

type Store = "messages" | "outbox" | "uploads" | "meta";

async function tx<T>(stores: Store[], mode: IDBTransactionMode, run: (t: IDBTransaction) => IDBRequest<T> | void) {
  const db = await opened;
  if (!db) return undefined;
  return new Promise<T | undefined>((resolve, reject) => {
    const t = db.transaction(stores, mode, { durability: "relaxed" });
    const req = run(t);
    t.oncomplete = () => resolve(req ? req.result : undefined);
    t.onerror = t.onabort = () => reject(t.error);
  }).catch((e) => {
    console.warn("Local storage failed", e);
    return undefined;
  });
}

/** Stores messages, never replacing a newer version. Tombstones are kept, so an old page can't revive them. False if they couldn't be stored. */
export const saveMessages = async (messages: Message[], meta: Record<string, unknown> = {}) =>
  (await tx(["messages", "meta"], "readwrite", (t) => {
    const store = t.objectStore("messages");
    for (const m of messages) {
      const get = store.get(m.id);
      get.onsuccess = () => {
        if (!get.result || get.result.seq < m.seq!) store.put(m);
      };
    }
    for (const [key, value] of Object.entries(meta)) t.objectStore("meta").put(value, key);
    return store.count();
  })) !== undefined;

/** Messages older than `before`, oldest first: everything back to `until`, and up to `limit` older ones. */
export async function messagesBefore(before: number, limit: number, until = Infinity) {
  const found: Message[] = [];
  let left = limit;
  await tx(["messages"], "readonly", (t) => {
    const range = IDBKeyRange.upperBound(before, true);
    const req = t.objectStore("messages").index("created_at").openCursor(range, "prev");
    req.onsuccess = () => {
      const c = req.result;
      if (!c) return;
      if (!c.value.deleted) {
        found.push(c.value);
        if (c.value.created_at < until) left--;
      }
      if (left) c.continue();
    };
  });
  return found.reverse();
}

export const getMessage = (id: string) => tx<Message>(["messages"], "readonly", (t) => t.objectStore("messages").get(id));
/** Oldest first, or undefined when the browser refuses storage. */
export const allMessages = () => tx<Message[]>(["messages"], "readonly", (t) => t.objectStore("messages").index("created_at").getAll());

export const getMeta = <T>(key: string) => tx<T>(["meta"], "readonly", (t) => t.objectStore("meta").get(key));
export const setMeta = (key: string, value: unknown) =>
  tx(["meta"], "readwrite", (t) => void t.objectStore("meta").put(value, key));

export const allOps = async () => (await tx<Op[]>(["outbox"], "readonly", (t) => t.objectStore("outbox").getAll())) ?? [];
export const putOp = (op: Op) => tx(["outbox"], "readwrite", (t) => void t.objectStore("outbox").put(op));
export const removeOps = (ops: Op[]) =>
  tx(["outbox", "uploads"], "readwrite", (t) => {
    for (const op of ops) {
      t.objectStore("outbox").delete(op.n);
      for (const f of op.files) t.objectStore("uploads").delete(f.id);
    }
  });

export interface Upload {
  file: Blob;
  thumb: Blob | null;
}
export const putUpload = (id: string, u: Upload) =>
  tx(["uploads"], "readwrite", (t) => void t.objectStore("uploads").put(u, id));
export const getUpload = (id: string) => tx<Upload>(["uploads"], "readonly", (t) => t.objectStore("uploads").get(id));

export const clear = (stores: Store[] = ["messages", "outbox", "uploads", "meta"]) =>
  tx(stores, "readwrite", (t) => stores.forEach((s) => t.objectStore(s).clear()));
