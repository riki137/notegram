import { api, ApiError, headers, server } from "./api";
import { FRAME, SEALED_FRAME, sealedSize, sealPart, sealThumb } from "./crypto";
import type { Upload } from "./db";
import type { FileInfo } from "./types";

const MIN_CHUNK = 256 * 1024;
const STALLED = 30_000;
let chunkSize = 8 * 1024 * 1024;

/** Uploads what the server doesn't have yet. Calling it again after any failure resumes. */
export async function sendFile(f: FileInfo, { file, thumb }: Upload, signal: AbortSignal, progress: (part: number) => void) {
  const size = sealedSize(file.size);
  let { received } = await api<{ received: number }>("POST", "/api/files", { id: f.id, size });
  while (received < size) {
    signal.throwIfAborted();
    const frame = Math.floor(received / SEALED_FRAME);
    const start = frame * SEALED_FRAME;
    try {
      received = await patch(f.id, await sealPart(f.key, file, frame * FRAME, Math.floor(chunkSize / SEALED_FRAME) * FRAME), start, signal, (sent) =>
        progress((start + sent) / size),
      );
    } catch (e) {
      // A proxy in front of the server allows only smaller requests.
      if (e instanceof ApiError && e.status === 413 && chunkSize > MIN_CHUNK) chunkSize /= 2;
      else throw e;
    }
  }
  if (thumb) {
    await fetch(`${server.url}/api/files/${f.id}/thumb`, { method: "PUT", headers: headers(), body: await sealThumb(f.key, thumb), signal });
  }
}

/** XMLHttpRequest, because fetch can't report upload progress. */
function patch(id: string, chunk: Blob, offset: number, signal: AbortSignal, progress: (sent: number) => void) {
  return new Promise<number>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    const abort = () => xhr.abort();
    let timer = 0;
    const alive = () => {
      clearTimeout(timer);
      timer = window.setTimeout(abort, STALLED);
    };
    xhr.open("PATCH", `${server.url}/api/files/${id}?offset=${offset}`);
    for (const [k, v] of Object.entries(headers())) xhr.setRequestHeader(k, v);
    xhr.upload.onprogress = (e) => (alive(), progress(e.loaded));
    xhr.onload = () => {
      let body: { received?: number; error?: string } = {};
      try {
        body = JSON.parse(xhr.responseText);
      } catch {} // an error page from a proxy
      if (xhr.status === 200 && body.received !== undefined) resolve(body.received);
      else reject(new ApiError(xhr.status, body.error ?? `The server answered with error ${xhr.status}`));
    };
    xhr.onerror = xhr.onabort = () => reject(new TypeError("Connection lost"));
    xhr.onloadend = () => (clearTimeout(timer), signal.removeEventListener("abort", abort));
    signal.addEventListener("abort", abort);
    alive();
    xhr.send(chunk);
  });
}
