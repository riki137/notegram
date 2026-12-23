// Opens the app without the network, keeps recent pictures, and receives files from the system share menu.
const SHELL = "shell-__VERSION__";
const FILES = "__FILES__";
const MEDIA = "media-1";
const MEDIA_LIMIT = 600;

addEventListener("install", (e) => e.waitUntil(caches.open(SHELL).then((c) => c.addAll(FILES))));
addEventListener("activate", (e) =>
  e.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith("shell-") && k !== SHELL).map((k) => caches.delete(k))))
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
  if (at("/thumbs/") || (at("/files/") && request.destination === "image")) return e.respondWith(media(e));
  if (at("/files/")) return;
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
