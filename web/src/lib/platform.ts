import { ui } from "./ui.svelte";
import { fileUrl, isDesktop } from "./api";
import type { FileInfo } from "./types";

/** The few things a browser tab and the desktop app do differently. */
const invoke = (command: string, args?: object): Promise<any> => (window as any).__TAURI__.core.invoke(command, args);

export const isTouch = matchMedia("(pointer: coarse)").matches;

/** Types a viewer can open. Everything else is only saved, so a click never starts a program. */
export const canOpen = (f: FileInfo) => /^(text|image|video|audio)\/|^application\/pdf$/.test(f.mime);

const desktop = (command: "save_file" | "open_file", f: FileInfo) =>
  invoke(command, { url: fileUrl(f, command === "save_file"), name: f.name }).catch(() => ui.say(`${f.name} couldn't be downloaded`));

export async function save(f: FileInfo) {
  if (isDesktop) return desktop("save_file", f);
  const a = document.createElement("a");
  a.href = fileUrl(f, true);
  a.download = f.name;
  a.click();
}

export async function open(f: FileInfo) {
  if (!canOpen(f)) return save(f);
  if (isDesktop) return desktop("open_file", f);
  window.open(fileUrl(f), "_blank", "noopener");
}

export function openLink(e: MouseEvent, url: string) {
  if (!isDesktop) return;
  e.preventDefault();
  void invoke("open_link", { url });
}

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
    const img = await createImageBitmap(await (await fetch(fileUrl(f))).blob());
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
