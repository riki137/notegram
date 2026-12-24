import { expect, test } from "@playwright/test";
import { createHash } from "node:crypto";
import { fromPassword, legacyHash, Notes, oldNotesKey, openFile, sealedSize, sealPart, unwrapKey, wrapKey } from "../src/lib/crypto";
import { matcher } from "../src/lib/text";

const key = "07".repeat(32);
const id = "00000000-0000-7000-8000-000000000001";
const data = Uint8Array.from({ length: 150_000 }, (_, i) => i % 251);
const sha256 = async (b: Blob) => createHash("sha256").update(new Uint8Array(await b.arrayBuffer())).digest("hex");

test.beforeEach(({ browserName }) => test.skip(browserName !== "chromium", "runs without a browser, once is enough"));

/** The same values are checked in server/src/seal.rs and in the Android tests. */
test("formats match the server and the Android app", async () => {
  const k = await fromPassword("00112233445566778899aabbccddeeff", " Me", "password1");
  expect(k.auth).toBe("61800f824f13315c4e29f70d4d8bb3f5e8b64b1548162248eceabcbc162fdaab");
  expect(unwrapKey(k.wrap, "GC+WCwgD/H39kKsGO/8+pHxadA6s2rv8y9MkmN1ui9YD7PgD0vXH+MCCI4NqFEpf8AaktFdfNtu/bwW1")).toBe(key);
  expect(await legacyHash("password1", "000102030405060708090a0b0c0d0e0f")).toBe("61c8374effe66cae3d2fe355f181a4a45621ffae860b879e6540b6df0aee8580");
  const note = "CyXmIsvqOfFkF5oQz30ZcnXZcNsW9IG4CNus2gfyC4EkGw7W6QCadindULPs9nIYOF/fubso9bkuvTi1yb3hd5LHoQ==";
  expect(new Notes(key).open(id, note)).toEqual({ body: "Žltý kôň 🐎", files: [] });
  const file = await sealPart(key, new Blob([data]), 0, 1e9);
  expect(file.size).toBe(sealedSize(data.length));
  expect(await sha256(file)).toBe("c74b51dc2e9c9501456dd003770d8dab3b8945c4c5717e387ad673d4b1b2ae53");
});

test("passwords work without WebAssembly", async () => {
  const wasm = globalThis.WebAssembly;
  delete (globalThis as any).WebAssembly;
  try {
    expect(await legacyHash("password1", "000102030405060708090a0b0c0d0e0f")).toBe("61c8374effe66cae3d2fe355f181a4a45621ffae860b879e6540b6df0aee8580");
  } finally {
    globalThis.WebAssembly = wasm;
  }
});

test("anything changed by the server is refused", async () => {
  const notes = new Notes(key);
  const note = notes.seal(id, { body: "x" });
  expect(() => notes.open(id.replace("1", "2"), note)).toThrow(); // moved to another note
  expect(() => notes.open(id, `${note[0] === "A" ? "B" : "A"}${note.slice(1)}`)).toThrow();
  expect(() => new Notes("08".repeat(32)).open(id, note)).toThrow();
  expect(() => unwrapKey(new Uint8Array(32), wrapKey(new Uint8Array(32).fill(1), key))).toThrow();
  expect(oldNotesKey(key)).not.toBe(key);

  const sealed = await sealPart(key, new Blob([data]), 0, 1e9);
  const open = (b: Blob) => openFile(key, data.length, "a/b", b.stream());
  expect(await sha256(await open(sealed))).toBe(await sha256(new Blob([data])));
  const frame = 64 * 1024 + 16;
  await expect(open(sealed.slice(0, 2 * frame))).rejects.toThrow("not complete");
  await expect(open(new Blob([sealed.slice(frame, 2 * frame), sealed.slice(0, frame), sealed.slice(2 * frame)]))).rejects.toThrow();
});

test("an upload that continues later sends the same bytes", async () => {
  const whole = await sealPart(key, new Blob([data]), 0, 1e9);
  const rest = await sealPart(key, new Blob([data]), 64 * 1024, 1e9);
  expect(await sha256(rest)).toBe(await sha256(whole.slice(64 * 1024 + 16)));
});

test("search ignores accents and matches the beginning of words", () => {
  expect(matcher("  zlt KO ")("Žltý kôň")).toBe(true);
  expect(matcher("fakt")("text\nFaktúra 2026.pdf")).toBe(true);
  expect(matcher("ltý")("Žltý kôň")).toBe(false);
  expect(matcher('"*()')("anything")).toBe(false);
});
