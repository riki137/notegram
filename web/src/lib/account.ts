import { api, ApiError, deviceName, isDesktop, server, setServer } from "./api";
import { fromPassword, legacyHash, newKey, Notes, oldNotesKey, unwrapKey, wrapKey } from "./crypto";
import { store } from "./store.svelte";
import type { Me, WireMessage } from "./types";
import { hexToBytes } from "@noble/hashes/utils.js";

/** The account's key. It stays on this device next to the notes, so nobody has to type the password again. */
export let key = localStorage.getItem("key") ?? "";
export let notes = key ? new Notes(key) : undefined;

export function setKey(k: string) {
  key = k;
  notes = k ? new Notes(k) : undefined;
  if (k) localStorage.setItem("key", k);
  else localStorage.removeItem("key");
}

export interface SignedIn {
  me: Me;
  key: string;
}
interface Session {
  user: Me;
  /** Encrypted. Null until the first device creates it. */
  key: string | null;
  token?: string;
  media_key?: string;
  /** The account still has its password from version 0.1. This is the salt. */
  legacy?: string;
}
export interface Status {
  app: string;
  id?: string;
  needs_setup: boolean;
}

export async function status() {
  const s = await api<Status>("GET", "/api/status");
  if (s.app !== "notegram") throw new ApiError(0, "There is no Notegram server at this address.");
  if (!s.id) throw new ApiError(0, "This server is too old for this app. Update the server first.");
  return s;
}
const passwordKeys = async (name: string, password: string) => fromPassword((await status()).id!, name, password);

const accept = (s: Session) => {
  if (s.token) setServer({ url: server.url, token: s.token, media_key: s.media_key! });
};

export async function signIn(name: string, password: string, setup: boolean): Promise<SignedIn> {
  const { auth, wrap } = await passwordKeys(name, password);
  const path = setup ? "/api/setup" : "/api/login";
  const body = { name, auth, device: deviceName(), native: isDesktop };
  let s = await api<Session>("POST", path, body);
  if (s.legacy) s = await api<Session>("POST", path, { ...body, legacy: await legacyHash(password, s.legacy) });
  accept(s);
  try {
    return { me: s.user, key: await accountKey(s, wrap) };
  } catch (e) {
    // Without the key this device must not stay signed in.
    await api("POST", "/api/logout").catch(() => {});
    throw e;
  }
}

async function accountKey(s: Session, wrap: Uint8Array) {
  if (s.key) {
    try {
      return unwrapKey(wrap, s.key);
    } catch {} // the password was reset on the server, which can't do anything about the key
  }
  const mine = store.me?.id === s.user.id ? key : "";
  if (s.key && !(mine && (await fits(mine))))
    throw new ApiError(0, "The password was reset on the server, but your notes are still locked with the old one. Sign in first on a device where you used Notegram before, then here.");
  const k = mine || newKey();
  await api("PUT", "/api/key", { key: wrapKey(wrap, k), replaces: s.key, old_notes_key: s.key ? null : oldNotesKey(k) });
  return k;
}

/** Whether the notes on the server can be read with this key. */
async function fits(k: string) {
  const { messages } = await api<{ messages: WireMessage[] }>("GET", "/api/messages");
  try {
    if (messages[0]) new Notes(k).open(messages[0].id, messages[0].data!);
    return true;
  } catch {
    return false;
  }
}

/** What the QR code says after the #. The server knows the first half and never sees the second, which decrypts the key. */
export async function createPairCode() {
  const secret = newKey();
  const { code } = await api("POST", "/api/pair", { key: wrapKey(hexToBytes(secret), key) });
  return `${code}.${secret}`;
}

export async function claim(pairCode: string): Promise<SignedIn> {
  const [code, secret] = pairCode.split(".");
  if (!/^[0-9a-f]{64}$/.test(secret)) throw new ApiError(0, "This code is not complete. Create a new one in Settings.");
  const s = await api<Session>("POST", "/api/pair/claim", { code, device: deviceName(), native: isDesktop });
  accept(s);
  return { me: s.user, key: unwrapKey(hexToBytes(secret), s.key!) };
}

export async function changePassword(old: string, fresh: string) {
  const { name } = store.me!;
  const [before, after] = [await passwordKeys(name, old), await passwordKeys(name, fresh)];
  await api("POST", "/api/password", { old: before.auth, new: after.auth, key: wrapKey(after.wrap, key) });
}

/** The person's first device creates their key, so the admin never has it. */
export async function addPerson(name: string, password: string) {
  await api("POST", "/api/users", { name, auth: (await passwordKeys(name, password)).auth });
}
