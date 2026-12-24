import { expect, type Page } from "@playwright/test";
import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { networkInterfaces } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "./server";

const note = (p: Page) => p.getByLabel("Note", { exact: true });
const bubbles = (p: Page) => p.locator("article");
async function write(p: Page, text: string) {
  await note(p).fill(text);
  await p.getByRole("button", { name: /^Save( changes)?$/ }).click();
}
const attach = (p: Page, name: string, mimeType: string, buffer: Buffer) => p.locator('input[type="file"]').setInputFiles({ name, mimeType, buffer });

/** Ten seconds of silence. A WAV file plays in every browser and its length is easy to check. */
function wav() {
  const data = Buffer.alloc(44 + 8000 * 2 * 10 * 4);
  data.write("RIFF", 0), data.writeUInt32LE(data.length - 8, 4), data.write("WAVEfmt ", 8), data.writeUInt32LE(16, 16);
  data.writeUInt16LE(1, 20), data.writeUInt16LE(1, 22), data.writeUInt32LE(32000, 24), data.writeUInt32LE(64000, 28);
  data.writeUInt16LE(2, 32), data.writeUInt16LE(16, 34), data.write("data", 36), data.writeUInt32LE(data.length - 44, 40);
  return data;
}

test("the server never has anything readable", async ({ server, browser }) => {
  const page = await server.device(browser);
  const requests: string[] = [];
  page.on("request", (r) => requests.push(r.url() + (r.postData() ?? "")));
  await write(page, "secret-text");
  await attach(page, "secret-name.txt", "text/x-secret", Buffer.from("secret-content"));
  await write(page, "secret-caption");
  await expect(page.getByTitle("Saved")).toHaveCount(2);
  await bubbles(page).first().click({ button: "right" });
  await page.getByRole("menuitem", { name: "Edit" }).click();
  await write(page, "secret-edit");
  await expect(bubbles(page).first()).toContainText("edited");
  await page.getByRole("button", { name: "Search" }).click();
  await page.getByRole("searchbox").fill("secret-name");
  await expect(page.locator(".results li")).toHaveCount(1);

  const key = await page.evaluate(() => localStorage.getItem("key")!);
  const seen = server.disk().toString("latin1") + requests.join("\n");
  expect(requests.length).toBeGreaterThan(3);
  for (const s of ["secret", "password1", key]) expect(seen).not.toContain(s);
});

test("the password is typed once and changing it keeps the notes", async ({ server, browser }) => {
  const [a, b] = [await server.device(browser), await server.device(browser)];
  await write(a, "kept");
  await expect(bubbles(b)).toHaveCount(1);
  await a.reload();
  await expect(bubbles(a)).toContainText("kept");
  await expect(note(a)).toBeVisible();

  await a.getByRole("button", { name: "Settings" }).click();
  await a.getByRole("button", { name: "Change password" }).click();
  await a.getByLabel("Current password").fill("password1");
  await a.getByLabel("New password").fill("password2");
  await a.getByRole("button", { name: "Change password" }).click();
  await expect(a.getByText("Password changed")).toBeVisible();
  await server.signIn(b, "password2");
  await expect(bubbles(b)).toContainText("kept");
  const c = await (await browser.newContext()).newPage();
  await c.goto(server.url);
  await server.signIn(c, "password2");
  await expect(bubbles(c)).toContainText("kept");
});

test("a password reset on the server is repaired by a device that has the key", async ({ server, browser }) => {
  const old = await server.device(browser);
  await write(old, "still here");
  await expect(old.getByTitle("Saved")).toHaveCount(1);
  expect(await server.command(["passwd", "me"], "password3\n")).toBe(0);
  const fresh = await (await browser.newContext()).newPage();
  await fresh.goto(server.url);
  await server.signIn(fresh, "password3");
  await expect(fresh.getByRole("alert")).toContainText("Sign in first on a device");

  await old.reload();
  await server.signIn(old, "password3");
  await expect(bubbles(old)).toContainText("still here");
  await expect(note(old)).toBeVisible();
  await fresh.getByRole("button", { name: "Sign in" }).click();
  await expect(bubbles(fresh)).toContainText("still here");
});

test("sound and video play from any point without downloading everything", async ({ server, browser }) => {
  const page = await server.device(browser);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await expect.poll(() => page.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true);
  const sound = wav();
  await attach(page, "sound.wav", "audio/wav", sound);
  await write(page, "");
  const audio = page.locator("audio");
  await expect(audio).toBeAttached();
  const src = await audio.evaluate((a: HTMLAudioElement) => a.src);
  expect(src).toContain("/files/");
  await audio.evaluate((a: HTMLAudioElement) => (a.preload = "metadata"));
  await expect.poll(() => audio.evaluate((a: HTMLAudioElement) => Math.round(a.duration))).toBe(10);
  await audio.evaluate((a: HTMLAudioElement) => new Promise((r) => ((a.onseeked = r), (a.currentTime = 7))));
  expect(await audio.evaluate((a: HTMLAudioElement) => a.error)).toBeNull();
});

test("everything works on a plain http:// address too", async ({ server, browser }) => {
  server.host = Object.values(networkInterfaces()).flat().find((i) => i!.family === "IPv4" && !i!.internal)!.address;
  const [a, b] = [await server.device(browser), await server.device(browser)];
  expect(await a.evaluate(() => [typeof crypto.subtle, "serviceWorker" in navigator])).toEqual(["undefined", false]);
  await attach(a, "page.html", "text/html", Buffer.from("<script>opener.x=1</script>hi"));
  await write(a, "a page");
  await attach(a, "sound.wav", "audio/wav", wav());
  await write(a, "a sound");
  await expect(bubbles(b)).toHaveCount(2);
  await expect.poll(() => b.locator("audio").evaluate((x: HTMLAudioElement) => x.src)).toContain("blob:");

  const [download] = await Promise.all([b.waitForEvent("download"), b.getByRole("button", { name: "Save page.html" }).click()]);
  expect(download.suggestedFilename()).toBe("page.html");
  expect(readFileSync(await download.path(), "utf8")).toContain("hi");
  // Without a service worker the file opens as a part of the app, so it must not run.
  const [tab] = await Promise.all([b.waitForEvent("popup"), b.locator('button[title="Open"]').first().click()]);
  await tab.waitForURL("blob:**");
  await expect(tab.locator("body")).toContainText("<script>");
  expect(await b.evaluate(() => (window as any).x)).toBeUndefined();
});

test("an opened page can't reach the notes", async ({ server, browser, browserName }) => {
  test.skip(browserName !== "chromium", "Playwright's WebKit doesn't give new tabs to the service worker");
  const page = await server.device(browser);
  await expect.poll(() => page.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true);
  await attach(page, "page.html", "text/html", Buffer.from("<body>opened<script>try{document.body.append(localStorage.key)}catch{document.body.append('-blocked')}</script>"));
  await write(page, "");
  await expect(page.getByTitle("Saved")).toHaveCount(1);
  const [tab] = await Promise.all([page.context().waitForEvent("page"), page.locator('button[title="Open"]').click()]);
  await expect(tab.locator("body")).toHaveText("opened-blocked");
});

test("notes from version 0.1 are encrypted after the first sign-in", async ({ server, browser }) => {
  await server.stop();
  rmSync(server.dir, { recursive: true });
  server.account = false;
  mkdirSync(join(server.dir, "files"), { recursive: true });
  const db = new DatabaseSync(join(server.dir, "notegram.db"));
  db.exec(readFileSync(join(import.meta.dirname, "../../server/src/schema.sql"), "utf8"));
  // "password1", hashed by version 0.1.
  const salt = Buffer.from([...Array(16).keys()]).toString("base64").replace(/=+$/, "");
  const hash = Buffer.from("61c8374effe66cae3d2fe355f181a4a45621ffae860b879e6540b6df0aee8580", "hex").toString("base64").replace(/=+$/, "");
  db.prepare("INSERT INTO user VALUES (1, 'me', ?, 1, 40)").run(`$argon2id$v=19$m=7168,t=5,p=1$${salt}$${hash}`);
  db.exec("INSERT INTO thread (id, user_id, is_default) VALUES (1, 1, 1)");
  const message = db.prepare("INSERT INTO message (id, user_id, thread_id, body, search, created_at, seq) VALUES (?, 1, 1, ?, ?, ?, ?)");
  for (let i = 1; i <= 40; i++) message.run(crypto.randomUUID(), `readable ${i}.`, `readable ${i}.`, 1.7e12 + i, i);
  const [file, unfinished] = [crypto.randomUUID(), crypto.randomUUID()];
  const insert = db.prepare("INSERT INTO file (id, user_id, name, mime, size) VALUES (?, 1, 'readable.txt', 'text/plain', ?)");
  const content = "readable content ".repeat(10_000);
  insert.run(file, content.length), insert.run(unfinished, 99);
  db.exec(`INSERT INTO message_file VALUES (40, '${file}', 0); PRAGMA user_version = 1`);
  db.close();
  writeFileSync(join(server.dir, "files", file), content);
  writeFileSync(join(server.dir, "files", unfinished), "readable");
  await server.start();

  const page = await server.device(browser);
  await expect(bubbles(page)).toHaveCount(40);
  await expect(bubbles(page).last()).toContainText("readable 40.");
  await expect(bubbles(page).last()).toContainText("readable.txt");
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("button", { name: "Save readable.txt" }).click()]);
  expect(readFileSync(await download.path(), "utf8")).toBe(content);
  await bubbles(page).first().click({ button: "right" });
  await page.getByRole("menuitem", { name: "Edit" }).click();
  await write(page, "changed");
  await expect(bubbles(page).first()).toContainText("edited");

  await expect.poll(() => server.disk().includes("readable")).toBe(false);
  const other = await server.device(browser);
  await expect(bubbles(other)).toHaveCount(40);
  await expect(bubbles(other).first()).toContainText("changed");
});
