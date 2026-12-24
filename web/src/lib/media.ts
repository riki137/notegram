import { rgbaToThumbHash, thumbHashToDataURL } from "thumbhash";
import { fileUrl, headers, thumbUrl, toError, uuid } from "./api";
import { newKey, openFile, openThumb } from "./crypto";
import type { FileInfo } from "./types";

export interface Prepared {
  file: File;
  thumb: Blob | null;
  info: FileInfo;
}

const THUMB = 960;
/** Shown inline as they are, so there is nothing to gain from a thumbnail and animations keep moving. */
const AS_IS = /^image\/(gif|webp)$/;

/** Browsers don't know every extension, and some report nothing for files from other apps. */
const TYPES: Record<string, string> = {
  apk: "application/vnd.android.package-archive",
  md: "text/markdown",
  webp: "image/webp",
  heic: "image/heic",
};

/** Measures an image or video and makes its thumbnail here, because the server is too small to decode media. */
export async function prepare(file: File): Promise<Prepared> {
  const extension = file.name.split(".").pop()!.toLowerCase();
  const info: FileInfo = {
    id: uuid(),
    name: file.name || `file.${file.type.split("/")[1] ?? "bin"}`,
    mime: file.type || TYPES[extension] || "application/octet-stream",
    size: file.size,
    width: null,
    height: null,
    duration: null,
    thumbhash: null,
    has_thumb: false,
    key: newKey(),
  };
  let thumb: Blob | null = null;
  const url = URL.createObjectURL(file);
  try {
    if (info.mime.startsWith("image/") && info.mime !== "image/svg+xml") {
      const img = new Image();
      img.src = url;
      await img.decode();
      thumb = await draw(img, img.naturalWidth, img.naturalHeight, info);
      if (AS_IS.test(info.mime) || thumb!.size > file.size) thumb = null;
    } else if (info.mime.startsWith("video/")) {
      const video = await firstFrame(url);
      info.duration = Number.isFinite(video.duration) ? video.duration : null;
      thumb = await draw(video, video.videoWidth, video.videoHeight, info);
    }
  } catch {
    // This browser can't show it. It is still saved, as a plain file.
    info.width = info.height = null;
    thumb = null;
  } finally {
    URL.revokeObjectURL(url);
  }
  info.has_thumb = !!thumb;
  return { file, thumb, info };
}

function firstFrame(url: string) {
  return new Promise<HTMLVideoElement>((resolve, reject) => {
    const v = document.createElement("video");
    const timer = setTimeout(() => reject(new Error("timeout")), 8000);
    v.muted = v.playsInline = true;
    v.preload = "auto";
    v.onloadeddata = () => (v.currentTime = Math.min(0.1, v.duration / 2 || 0));
    v.onseeked = () => (clearTimeout(timer), v.videoWidth ? resolve(v) : reject(new Error("no picture")));
    v.onerror = () => (clearTimeout(timer), reject(new Error("can't decode")));
    v.src = url;
    v.load(); // iOS doesn't start without it
  });
}

function canvas(source: CanvasImageSource, w: number, h: number, max: number) {
  const scale = Math.min(1, max / Math.max(w, h));
  const c = document.createElement("canvas");
  c.width = Math.max(1, Math.round(w * scale));
  c.height = Math.max(1, Math.round(h * scale));
  const ctx = c.getContext("2d")!;
  ctx.drawImage(source, 0, 0, c.width, c.height);
  return { c, ctx };
}

async function draw(source: CanvasImageSource, w: number, h: number, info: FileInfo) {
  if (!w || !h) throw new Error("no size");
  info.width = w;
  info.height = h;
  const tiny = canvas(source, w, h, 100);
  const pixels = tiny.ctx.getImageData(0, 0, tiny.c.width, tiny.c.height);
  info.thumbhash = btoa(String.fromCharCode(...rgbaToThumbHash(pixels.width, pixels.height, pixels.data)));
  const { c } = canvas(source, w, h, THUMB);
  const encode = (type: string) => new Promise<Blob | null>((r) => c.toBlob(r, type, 0.8));
  const webp = await encode("image/webp");
  // Safari can't write WebP and returns PNG instead, which is several times larger than JPEG.
  return webp?.type === "image/webp" ? webp : encode("image/jpeg");
}

async function download(url: string) {
  const res = await fetch(url, { headers: headers() });
  if (!res.ok) throw await toError(res);
  return res;
}
export const loadThumb = async (f: FileInfo) => openThumb(f.key, await (await download(thumbUrl(f.id))).blob());
export const loadFile = async (f: FileInfo, progress?: (part: number) => void) =>
  openFile(f.key, f.size, f.mime, (await download(fileUrl(f.id))).body!, progress);

const blurs = new Map<string, string>();
/** The tiny blurred preview that fills the space until the picture arrives. */
export function blur(hash: string | null) {
  if (!hash) return "";
  let url = blurs.get(hash);
  if (url === undefined) {
    try {
      url = thumbHashToDataURL(Uint8Array.from(atob(hash), (c) => c.charCodeAt(0)));
    } catch {
      url = "";
    }
    blurs.set(hash, url);
  }
  return url;
}

export const isVisual = (f: FileInfo) => !!f.width && !!f.height && /^(image|video)\//.test(f.mime);
export const isVideo = (f: FileInfo) => f.mime.startsWith("video/");

export function formatSize(bytes: number) {
  const units = ["B", "KB", "MB", "GB", "TB"];
  const i = Math.min(units.length - 1, Math.floor(Math.log2(Math.max(bytes, 1)) / 10));
  const n = bytes / 1024 ** i;
  return `${n < 10 && i ? n.toFixed(1) : Math.round(n)} ${units[i]}`;
}

export function formatDuration(seconds: number) {
  const s = Math.round(seconds);
  const mm = Math.floor(s / 60) % 60;
  const ss = String(s % 60).padStart(2, "0");
  return s >= 3600 ? `${Math.floor(s / 3600)}:${String(mm).padStart(2, "0")}:${ss}` : `${mm}:${ss}`;
}
