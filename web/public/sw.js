// Opens the app without the network, keeps recent pictures, and receives files from the system share menu.
const SHELL = "shell-__VERSION__";
const FILES = "__FILES__";
const MEDIA = "media-2"; // encrypted, unlike media-1
const MEDIA_LIMIT = 600;

addEventListener("install", (e) => e.waitUntil(caches.open(SHELL).then((c) => c.addAll(FILES))));
addEventListener("activate", (e) =>
  e.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => (k.startsWith("shell-") && k !== SHELL) || k === "media-1").map((k) => caches.delete(k))))
      .then(() => clients.claim()),
  ),
);
addEventListener("message", (e) => e.data === "activate" && skipWaiting());

addEventListener("fetch", (e) => {
  const { request } = e;
  const url = new URL(request.url);
  const at = (prefix) => url.pathname.startsWith(prefix);
  if (url.origin !== location.origin || at("/api/")) return;
  if (request.method === "POST" && url.pathname === "/share") return e.respondWith(receiveShare(request));
  if (request.method !== "GET") return;
  // Players and new tabs can't decrypt by themselves. The app can, and asks with fetch().
  if (at("/files/") && request.destination) return e.respondWith(decrypted(request, url.pathname.slice(7)));
  if (at("/thumbs/") || at("/files/")) return e.respondWith(media(e));
  e.respondWith(shell(request.mode === "navigate" ? "/" : url.pathname, request));
});

async function shell(path, request) {
  return (await (await caches.open(SHELL)).match(path)) ?? fetch(request);
}

async function media(e) {
  const cache = await caches.open(MEDIA);
  const hit = await cache.match(e.request);
  if (hit) return hit;
  const res = await fetch(e.request);
  if (res.status === 200 && Number(res.headers.get("content-length")) < 20e6) {
    const copy = res.clone();
    e.waitUntil(store(cache, e.request, copy).catch(() => {})); // storage full: just not cached
  }
  return res;
}

async function store(cache, request, response) {
  await cache.put(request, response);
  const keys = await cache.keys(); // oldest first
  await Promise.all(keys.slice(0, Math.max(0, keys.length - MEDIA_LIMIT)).map((k) => cache.delete(k)));
}

/** The key, size, type and name of a file, stored by the app right before it uses the address. */
function fileInfo(id) {
  return new Promise((resolve) => {
    const req = indexedDB.open("notegram");
    req.onerror = () => resolve();
    req.onupgradeneeded = () => req.transaction.abort(); // there is no database, don't create an empty one
    req.onsuccess = () => {
      const get = req.result.transaction("meta").objectStore("meta").get(`file:${id}`);
      get.onsuccess = get.onerror = () => (req.result.close(), resolve(get.result));
    };
  });
}

const FRAME = 64 * 1024; // the format is described in src/lib/crypto.ts
const SEALED = FRAME + 16;

/** Downloads from the frame where the wanted part starts, and decrypts one frame after another. */
async function decrypted(request, id) {
  const f = await fileInfo(id);
  if (!f) return fetch(request);
  const wanted = /^bytes=(\d*)-(\d*)$/.exec(request.headers.get("range") ?? "");
  let from = 0;
  let to = f.size - 1;
  if (wanted?.[1]) [from, to] = [Number(wanted[1]), Math.min(to, wanted[2] ? Number(wanted[2]) : to)];
  else if (wanted?.[2]) from = Math.max(0, f.size - Number(wanted[2]));
  if (wanted && from > to) return new Response(null, { status: 416, headers: { "Content-Range": `bytes */${f.size}` } });

  const raw = Uint8Array.from(f.key.match(/../g), (h) => parseInt(h, 16));
  const key = await crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["decrypt"]);
  let frame = Math.floor(from / FRAME);
  const last = Math.floor(Math.max(0, to) / FRAME);
  const abort = new AbortController();
  const res = await fetch(`/files/${id}`, {
    headers: wanted ? { Range: `bytes=${frame * SEALED}-${(last + 1) * SEALED - 1}` } : {},
    signal: abort.signal,
  });
  if (res.status !== (wanted ? 206 : 200)) return res.ok ? Response.error() : res;
  const reader = res.body.getReader();
  const buffer = new Uint8Array(SEALED);
  let filled = 0;
  let rest = new Uint8Array(0);
  const body = new ReadableStream({
    async pull(controller) {
      let ended = false;
      while (filled < SEALED && !ended) {
        if (!rest.length) {
          const { value, done } = await reader.read();
          if (done) ended = true;
          else rest = value;
        }
        const piece = rest.subarray(0, SEALED - filled);
        buffer.set(piece, filled);
        filled += piece.length;
        rest = rest.subarray(piece.length);
      }
      if (!filled) return frame > last || !f.size ? controller.close() : controller.error(new Error("The file is not complete"));
      const iv = new Uint8Array(12);
      new DataView(iv.buffer).setUint32(8, frame);
      const plain = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv }, key, buffer.slice(0, filled)));
      const start = frame * FRAME;
      controller.enqueue(plain.subarray(Math.max(0, from - start), Math.min(plain.length, to + 1 - start)));
      filled = 0;
      if (++frame > last) controller.close();
    },
    cancel: () => abort.abort(),
  });
  const headers = {
    "Content-Type": f.mime,
    "Content-Length": `${to - from + 1}`,
    "Accept-Ranges": "bytes",
    "X-Content-Type-Options": "nosniff",
    "Content-Disposition": `inline; filename*=UTF-8''${encodeURIComponent(f.name)}`,
  };
  if (wanted) headers["Content-Range"] = `bytes ${from}-${to}/${f.size}`;
  // Uploaded HTML and SVG may run scripts, but in an isolated origin that can't reach the notes.
  // PDFs are exempt because browsers refuse to open their viewer in a sandbox.
  if (f.mime !== "application/pdf") headers["Content-Security-Policy"] = "sandbox allow-scripts allow-popups";
  return new Response(body, { status: wanted ? 206 : 200, headers });
}

async function receiveShare(request) {
  const form = await request.formData();
  const cache = await caches.open("share");
  const text = ["title", "text", "url"].map((k) => form.get(k)).filter(Boolean).join("\n");
  if (text) await cache.put("/share/text", new Response(text));
  for (const [i, f] of form.getAll("files").entries()) {
    const headers = { "Content-Type": f.type, "X-Name": encodeURIComponent(f.name) };
    await cache.put(`/share/${i}`, new Response(f, { headers }));
  }
  return Response.redirect("/", 303);
}
