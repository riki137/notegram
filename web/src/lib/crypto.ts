/**
 * End-to-end encryption. The server only ever gets the output of this file, never a password or a key.
 *
 *   password --Argon2id--> root --HMAC--> auth: sent to the server instead of the password
 *                                    \--> wrap: encrypts the account's key, which the server keeps for new devices
 *   account's key --HMAC--> key for notes. A note holds the keys of its files.
 *
 * All of it is symmetric with 256-bit keys. There is no key exchange or signature, the parts a quantum computer breaks.
 * Not Web Crypto alone, because it doesn't exist on plain http:// addresses and can't do Argon2.
 */
import { gcm } from "@noble/ciphers/aes.js";
import { argon2idAsync } from "@noble/hashes/argon2.js";
import { hmac } from "@noble/hashes/hmac.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { argon2id } from "hash-wasm";

/** Files are encrypted in pieces, so that a video can start playing from the middle. */
export const FRAME = 64 * 1024;
export const SEALED_FRAME = FRAME + 16;

const utf8 = (s: string) => new TextEncoder().encode(s);
const random = (n: number) => crypto.getRandomValues(new Uint8Array(n));
const sub = (key: Uint8Array, use: string) => hmac(sha256, key, utf8(use));

export const newKey = () => bytesToHex(random(32));

function toBase64(b: Uint8Array) {
  let s = "";
  for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode(...b.subarray(i, i + 0x8000));
  return btoa(s);
}
const fromBase64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

/** `about` is what the text belongs to. The server can't pass it off as something else. */
function seal(key: Uint8Array, text: Uint8Array, about: string) {
  const nonce = random(12);
  const sealed = gcm(key, nonce, utf8(about)).encrypt(text);
  const out = new Uint8Array(12 + sealed.length);
  out.set(nonce);
  out.set(sealed, 12);
  return toBase64(out);
}

function unseal(key: Uint8Array, sealed: string, about: string) {
  const b = fromBase64(sealed);
  return gcm(key, b.subarray(0, 12), utf8(about)).decrypt(b.subarray(12));
}

/* ---------- Password ---------- */

export interface PasswordKeys {
  auth: string;
  wrap: Uint8Array;
}

/**
 * In WebAssembly, because JavaScript took 12 seconds in WebKit on a plain http:// address (0.6 on localhost).
 * JavaScript is for browsers without WebAssembly, like Safari in Lockdown Mode.
 */
async function stretch(password: string, salt: Uint8Array, m: number, t: number) {
  const pass = utf8(password);
  try {
    return await argon2id({ password: pass, salt, memorySize: m, iterations: t, parallelism: 1, hashLength: 32, outputType: "binary" });
  } catch {
    return argon2idAsync(pass, salt, { m, t, p: 1, dkLen: 32 });
  }
}

/** Slow on purpose. `server` is the id from /api/status. */
export async function fromPassword(server: string, name: string, password: string): Promise<PasswordKeys> {
  // Only A-Z, because that is how the server compares names.
  const same = name.trim().replace(/[A-Z]/g, (c) => c.toLowerCase());
  const salt = sha256(utf8(`notegram\n${server}\n${same}`));
  const root = await stretch(password.normalize("NFC"), salt, 65536, 3);
  return { auth: bytesToHex(sub(root, "auth")), wrap: sub(root, "wrap") };
}

/** The hash that version 0.1 stored. The server compares it once, when the account is changed to the new kind. */
export const legacyHash = async (password: string, salt: string) =>
  bytesToHex(await stretch(password, hexToBytes(salt), 7168, 5));

export const wrapKey = (wrap: Uint8Array, key: string) => seal(wrap, hexToBytes(key), "key");
/** Throws when it was encrypted with another password. */
export const unwrapKey = (wrap: Uint8Array, wrapped: string) => bytesToHex(unseal(wrap, wrapped, "key"));

/** For notes from version 0.1, which the server encrypts itself. It gets this key and never the account's. */
export const oldNotesKey = (key: string) => bytesToHex(sub(hexToBytes(key), "old notes"));

/* ---------- Notes ---------- */

export class Notes {
  private key: Uint8Array;
  private old: Uint8Array;
  constructor(key: string) {
    this.key = sub(hexToBytes(key), "notes");
    this.old = sub(hexToBytes(key), "old notes");
  }
  seal(id: string, content: unknown) {
    return seal(this.key, utf8(JSON.stringify(content)), id);
  }
  open(id: string, data: string) {
    let text;
    try {
      text = unseal(this.key, data, id);
    } catch {
      text = unseal(this.old, data, id);
    }
    return JSON.parse(new TextDecoder().decode(text));
  }
}

/* ---------- Files ---------- */

export const sealedSize = (size: number) => size + Math.ceil(size / FRAME) * 16;

/** Every file has its own key, so counting is enough. An upload that continues later gives the same bytes again. */
function nonce(kind: 0 | 1, i: number) {
  const n = new Uint8Array(12);
  n[0] = kind;
  new DataView(n.buffer).setUint32(8, i);
  return n;
}

type Crypt = (data: Uint8Array<ArrayBuffer>, frame: number) => Promise<Uint8Array<ArrayBuffer>>;

/** The browser's own implementation where there is one. */
async function cipher(key: string, op: "encrypt" | "decrypt", kind: 0 | 1 = 0): Promise<Crypt> {
  const raw = hexToBytes(key) as Uint8Array<ArrayBuffer>;
  if (!crypto.subtle) return async (data, i) => gcm(raw, nonce(kind, i))[op](data) as Uint8Array<ArrayBuffer>;
  const k = await crypto.subtle.importKey("raw", raw, "AES-GCM", false, [op]);
  return async (data, i) => new Uint8Array(await crypto.subtle[op]({ name: "AES-GCM", iv: nonce(kind, i) }, k, data));
}

const bytes = async (b: Blob) => new Uint8Array(await b.arrayBuffer());

/** The encrypted form of a part of a file. `start` is a multiple of FRAME. */
export async function sealPart(key: string, file: Blob, start: number, length: number) {
  const encrypt = await cipher(key, "encrypt");
  const parts: Uint8Array<ArrayBuffer>[] = [];
  const end = Math.min(file.size, start + length);
  for (let at = start; at < end; at += FRAME) parts.push(await encrypt(await bytes(file.slice(at, Math.min(end, at + FRAME))), at / FRAME));
  return new Blob(parts);
}

export const sealThumb = async (key: string, thumb: Blob) => new Blob([await (await cipher(key, "encrypt", 1))(await bytes(thumb), 0)]);
export const openThumb = async (key: string, sealed: Blob) => new Blob([await (await cipher(key, "decrypt", 1))(await bytes(sealed), 0)]);

/** Decrypts a whole file while it is downloading. Throws if anything was changed or is missing. */
export async function openFile(key: string, size: number, type: string, body: ReadableStream<Uint8Array>, progress = (_: number) => {}) {
  const decrypt = await cipher(key, "decrypt");
  const reader = body.getReader();
  let parts: BlobPart[] = [];
  const frame = new Uint8Array(SEALED_FRAME);
  let filled = 0;
  let done = 0;
  const flush = async () => {
    const plain = await decrypt(frame.slice(0, filled), Math.floor(done / FRAME));
    done += plain.length;
    filled = 0;
    parts.push(plain);
    // The browser can move blobs to the disk, so a large file doesn't have to fit in memory.
    if (parts.length >= 256) parts = [new Blob(parts)];
    progress(done / size);
  };
  for (;;) {
    const { value, done: end } = await reader.read();
    if (end) break;
    for (let at = 0; at < value.length; ) {
      const piece = value.subarray(at, at + SEALED_FRAME - filled);
      frame.set(piece, filled);
      filled += piece.length;
      at += piece.length;
      if (filled === SEALED_FRAME) await flush();
    }
  }
  if (filled) await flush();
  if (done !== size) throw new Error("The file is not complete");
  return new Blob(parts, { type });
}
