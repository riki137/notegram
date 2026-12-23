/** In the desktop app the UI is local and the server is elsewhere; on the web both share an origin. */
export const isDesktop = "__TAURI__" in window;

interface Server {
  url: string;
  token: string;
  media_key: string;
}

/** Someone who types a bare address means https, except where a certificate is unlikely: on their own network. */
export function withScheme(address: string): string {
  const a = address.trim().replace(/\/+$/, "");
  if (/^https?:\/\//i.test(a)) return a;
  const local = /^(\[.*\]|\d+(\.\d+){3}|[^.:/]+|.*\.(local|lan|home|internal|localhost|home\.arpa))(:\d+)?$/i;
  return (local.test(a) ? "http://" : "https://") + a;
}

export let server: Server = JSON.parse(localStorage.getItem("server") ?? '{"url":"","token":"","media_key":""}');

export function setServer(s: Server) {
  server = s;
  localStorage.setItem("server", JSON.stringify(s));
}

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message);
  }
}

export function headers(): Record<string, string> {
  return server.token ? { Authorization: `Bearer ${server.token}` } : {};
}

/** Throws ApiError when the server answers with an error, TypeError or DOMException when it can't be reached. */
export async function api<T = any>(method: string, path: string, body?: unknown): Promise<T> {
  const res = await fetch(server.url + path, {
    method,
    headers: { ...headers(), ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    body: body === undefined ? undefined : JSON.stringify(body),
    // After a laptop wakes up, requests on old connections hang. Give up and retry on a new one.
    signal: AbortSignal.timeout(15_000),
  });
  if (!res.ok) throw await toError(res);
  return res.status === 204 || res.status === 201 ? (undefined as T) : res.json();
}

export async function toError(res: Response) {
  const message = await res.json().then((b) => b.error, () => null);
  // A proxy in front of a stopped server answers with its own error page. That is "unreachable", not a refusal.
  return new ApiError(res.status, message ?? `The server answered with error ${res.status}`);
}

function media(path: string, query = "") {
  const key = server.media_key ? `k=${server.media_key}` : "";
  const q = [key, query].filter(Boolean).join("&");
  return server.url + path + (q && `?${q}`);
}

export const thumbUrl = (id: string) => media(`/thumbs/${id}`);
export const fileUrl = (f: { id: string; name: string }, download = false) =>
  media(`/files/${f.id}/${encodeURIComponent(f.name.replace(/[/\\]/g, "_"))}`, download ? "dl=1" : "");

export function deviceName() {
  const ua = navigator.userAgent;
  const os =
    /iPhone|iPad/.exec(ua)?.[0] ?? /Android|Windows|Mac|Linux/.exec(ua)?.[0] ?? "Unknown device";
  if (isDesktop) return `${os} app`;
  const browser = /Edg|Firefox|OPR|Chrome|Safari/.exec(ua)?.[0] ?? "browser";
  return `${os}, ${{ Edg: "Edge", OPR: "Opera" }[browser] ?? browser}`;
}

/** UUIDv7. Not crypto.randomUUID, which doesn't exist on plain http:// addresses. */
export function uuid() {
  const b = crypto.getRandomValues(new Uint8Array(16));
  let t = Date.now();
  for (let i = 5; i >= 0; i--, t = Math.floor(t / 256)) b[i] = t % 256;
  b[6] = (b[6] & 0x0f) | 0x70;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
