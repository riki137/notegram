import { ui } from "./ui.svelte";
import { fileUrl, isDesktop, server } from "./api";
import { setMeta } from "./db";
import { loadFile } from "./media";
import { store } from "./store.svelte";
import type { FileInfo, Preview } from "./types";

/** The few things a browser tab and the desktop app do differently. */
const invoke = (command: string, args?: object): Promise<any> => (window as any).__TAURI__.core.invoke(command, args);

export const isTouch = matchMedia("(pointer: coarse)").matches;

/** Types a viewer can open. Everything else is only saved, so a click never starts a program. */
export const canOpen = (f: FileInfo) => /^(text|image|video|audio)\/|^application\/pdf$/.test(f.mime);

/** What the desktop app needs to download and decrypt a file by itself. */
const source = (f: FileInfo) => ({ url: `${fileUrl(f.id)}?k=${server.media_key}`, key: f.key, size: f.size, mime: f.mime, name: f.name });

const failed = (f: FileInfo) => ui.say(`${f.name} couldn't be downloaded`);

/**
 * An address that decrypts while it downloads, so a video starts at once and can be skipped through. Null where nothing
 * can do that: on plain http:// there is no service worker, and WebKitGTK plays only from the network or from memory.
 */
function streamUrl(f: FileInfo): string | null {
  if (isDesktop) return /Linux/.test(navigator.userAgent) ? null : (window as any).__TAURI__.core.convertFileSrc(JSON.stringify(source(f)), "stream");
  if (!navigator.serviceWorker?.controller) return null;
  // The service worker finds the key here. In the address it would end up in the browser's history.
  void setMeta(`file:${f.id}`, { key: f.key, size: f.size, mime: f.mime, name: f.name });
  return fileUrl(f.id);
}

/** Bigger ones are not downloaded a second time just to find out that the browser can't play them. */
const RETRY_LIMIT = 200 * 1024 * 1024;

/** For <video> and <audio>. */
export const play = (f: FileInfo) => (el: HTMLMediaElement) => {
  let url = "";
  let gone = false;
  const whole = () => loadFile(f).then((b) => void (gone || (el.src = url = URL.createObjectURL(b))), () => {});
  const stream = streamUrl(f);
  if (stream) {
    el.addEventListener("error", () => gone || f.size > RETRY_LIMIT || void whole(), { once: true });
    el.src = stream;
  } else void whole();
  return () => {
    gone = true;
    el.removeAttribute("src");
    URL.revokeObjectURL(url);
  };
};

/** Shows the progress in the message. */
async function fetchWhole(f: FileInfo) {
  store.progress[f.id] = 0;
  try {
    return await loadFile(f, (part) => (store.progress[f.id] = part));
  } finally {
    delete store.progress[f.id];
  }
}

export async function save(f: FileInfo) {
  if (isDesktop) return invoke("save_file", { file: source(f) }).catch(() => failed(f));
  try {
    // ponytail: the whole file goes through the browser's blob storage. Stream it with the service worker if someone
    // saves files too big for that, Safari can't do it though.
    const url = URL.createObjectURL(await fetchWhole(f));
    const a = document.createElement("a");
    a.href = url;
    a.download = f.name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
  } catch {
    failed(f);
  }
}

export async function open(f: FileInfo) {
  if (!canOpen(f)) return save(f);
  if (isDesktop) return invoke("open_file", { file: source(f) }).catch(() => failed(f));
  const stream = streamUrl(f);
  if (stream) return void window.open(stream, "_blank", "noopener");
  // Opened during the click, otherwise the browser blocks it.
  const tab = window.open("", "_blank");
  try {
    const blob = await fetchWhole(f);
    // This tab counts as a part of the app. A page or a drawing with a script in it could read the notes, so it is shown as text.
    const safe = /^(image\/(?!svg)|video\/|audio\/|application\/pdf$)/.test(f.mime) ? f.mime : "text/plain;charset=utf-8";
    const url = URL.createObjectURL(blob.slice(0, blob.size, safe));
    if (tab) tab.location.href = url;
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
  } catch {
    tab?.close();
    failed(f);
  }
}

export function openLink(e: MouseEvent, url: string) {
  if (!isDesktop) return;
  e.preventDefault();
  void invoke("open_link", { url });
}

/** Null when the page has no title. Throws when it can't be reached. Browsers don't let a page read other sites. */
export const fetchPreview: ((url: string) => Promise<Preview | null>) | null = isDesktop ? (url) => invoke("preview", { url }) : null;

export async function copy(text: string) {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    // navigator.clipboard doesn't exist on plain http:// addresses.
    const t = document.createElement("textarea");
    t.value = text;
    t.style.position = "fixed";
    t.style.opacity = "0";
    (document.querySelector("dialog[open]") ?? document.body).append(t);
    t.select();
    document.execCommand("copy");
    t.remove();
  }
}

export async function copyImage(f: FileInfo) {
  const png = async () => {
    const img = await createImageBitmap(await loadFile(f));
    const c = document.createElement("canvas");
    c.width = img.width;
    c.height = img.height;
    c.getContext("2d")!.drawImage(img, 0, 0);
    return new Promise<Blob>((r) => c.toBlob((b) => r(b!), "image/png"));
  };
  // Safari only allows this when the promise is handed over during the click.
  await navigator.clipboard.write([new ClipboardItem({ "image/png": png() })]);
}

/** Files on the clipboard. Office apps add a picture of copied text; the text is what was meant. */
export function pastedFiles(data: DataTransfer): File[] {
  const files = [...data.files];
  return data.types.includes("text/plain") && data.types.some((t) => t === "text/html" || t === "text/rtf") ? [] : files;
}

/** WebKitGTK gives web pages neither dropped files nor pasted images, so on Linux the app shell reads them. */
export async function onNativeFiles(add: (files: File[]) => void, hover: (over: boolean) => void) {
  if (!isDesktop) return;
  const { listen } = (window as any).__TAURI__.event;
  const read = async (paths: string[]) => {
    const files = await Promise.all(
      paths.map(async (path) => {
        const bytes: ArrayBuffer = await invoke("read_file", { path }).catch(() => null);
        return bytes && new File([bytes], path.split(/[/\\]/).pop()!, { type: guessType(path) });
      }),
    );
    add(files.filter(Boolean));
  };
  await listen("tauri://drag-enter", () => hover(true));
  await listen("tauri://drag-leave", () => hover(false));
  await listen("tauri://drag-drop", (e: { payload: { paths: string[] } }) => (hover(false), read(e.payload.paths)));
}

export async function nativeClipboardImage(): Promise<File | null> {
  if (!isDesktop || !/Linux/.test(navigator.userAgent)) return null;
  const png: ArrayBuffer | null = await invoke("clipboard_image").catch(() => null);
  return png?.byteLength ? new File([png], "Pasted image.png", { type: "image/png" }) : null;
}

function guessType(path: string) {
  const types: Record<string, string> = {
    png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif", webp: "image/webp", svg: "image/svg+xml",
    avif: "image/avif", mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime", mkv: "video/x-matroska",
    mp3: "audio/mpeg", ogg: "audio/ogg", wav: "audio/wav", m4a: "audio/mp4", flac: "audio/flac",
    pdf: "application/pdf", html: "text/html", htm: "text/html", txt: "text/plain", zip: "application/zip",
  };
  return types[path.split(".").pop()!.toLowerCase()] ?? "";
}

/** Text and files sent from the system's share menu, left for us by the service worker. */
export async function sharedContent() {
  if (!("caches" in window)) return null;
  const cache = await caches.open("share");
  const keys = await cache.keys();
  if (!keys.length) return null;
  let text = "";
  const files: File[] = [];
  for (const k of keys) {
    const res = (await cache.match(k))!;
    const name = res.headers.get("X-Name");
    if (name === null) text = await res.text();
    else files.push(new File([await res.blob()], decodeURIComponent(name), { type: res.headers.get("Content-Type") ?? "" }));
    await cache.delete(k);
  }
  return { text, files };
}
