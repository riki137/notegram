import { expect, type Browser, type Page } from "@playwright/test";
import { networkInterfaces } from "node:os";
import { renderSVG } from "uqr";
import { test, type Server } from "./server";

const note = (p: Page) => p.getByLabel("Note", { exact: true });
const bubbles = (p: Page) => p.locator("article");
const saved = (p: Page) => p.getByTitle("Saved");
async function write(p: Page, text: string) {
  await note(p).fill(text);
  await p.getByRole("button", { name: "Save", exact: true }).click();
}

/** Pastes or drops a generated picture and other files, the way a browser delivers them. */
const deliver = (p: Page, kind: "paste" | "drop", files: ("png" | "html" | "apk")[]) =>
  p.evaluate(
    async ([kind, files]) => {
      const data = new DataTransfer();
      for (const [i, type] of files.entries()) {
        if (type === "png") {
          const c = document.createElement("canvas");
          [c.width, c.height] = [1200, 800];
          const x = c.getContext("2d")!;
          x.fillStyle = `hsl(${i * 90 + 160} 60% 45%)`;
          x.fillRect(0, 0, 1200, 800);
          for (let j = 0; j < 4000; j++) (x.fillStyle = `hsl(${j % 360} 70% 60%)`), x.fillRect((j * 73) % 1200, (j * 191) % 800, 9, 9);
          data.items.add(new File([await new Promise<Blob>((r) => c.toBlob((b) => r(b!)))], `p${i}.png`, { type: "image/png" }));
        } else if (type === "html") data.items.add(new File(["<script>parent.x=1</script>hi"], "page.html", { type: "text/html" }));
        else data.items.add(new File([new Uint8Array(3_000_000)], "app.apk"));
      }
      const event =
        kind === "paste"
          ? new ClipboardEvent("paste", { clipboardData: data, bubbles: true, cancelable: true })
          : new DragEvent("drop", { dataTransfer: data, bubbles: true, cancelable: true });
      document.querySelector("textarea")!.dispatchEvent(event);
    },
    [kind, files] as const,
  );

test("a note reaches another device at once @phone", async ({ server, browser }) => {
  const [pc, phone] = [await server.device(browser), await server.device(browser)];
  await write(pc, "first");
  await expect(bubbles(phone)).toHaveCount(1);

  // Clock starts at the click on one device and stops when the other has drawn it.
  await phone.evaluate(() => {
    const w = window as any;
    w.seen = new Promise((r) => new MutationObserver(() => document.body.innerText.includes("milk") && requestAnimationFrame(() => r(Date.now()))).observe(document.body, { subtree: true, childList: true }));
  });
  await note(pc).fill("milk, https://example.com/a_(b).");
  const sent = await pc.evaluate(() => {
    const t = Date.now();
    document.querySelector<HTMLButtonElement>("button.send")!.click();
    return t;
  });
  const ms = (await phone.evaluate(() => (window as any).seen)) - sent;
  console.log(`device to device: ${ms} ms`);
  expect(ms).toBeLessThan(150);
  await expect(phone.getByRole("link")).toHaveAttribute("href", "https://example.com/a_(b)");
  await expect(saved(pc)).toHaveCount(2);
  await expect(note(pc)).toHaveValue("");
});

/** The desktop app's page with a stand-in for its native part, which opens pages. */
async function desktop(server: Server, browser: Browser, preview: (url: string) => unknown) {
  const app = await (await browser.newContext()).newPage();
  await app.exposeFunction("preview", preview);
  await app.addInitScript(() => {
    const invoke = async (command: string, args: { url: string }) => (command === "preview" ? (window as any).preview(args.url) : null);
    (window as any).__TAURI__ = { core: { invoke }, event: { listen: async () => {} } };
  });
  await app.goto(server.url);
  await app.getByLabel("Server address").fill(server.url);
  await app.getByRole("button", { name: "Continue" }).click();
  await server.signIn(app);
  await note(app).waitFor();
  return app;
}

test("a link sent from a browser gets its title from the desktop app @phone", async ({ server, browser }) => {
  const url = "https://marmalade.example/a";
  const [pc, phone] = [await server.device(browser), await server.device(browser)];
  await write(pc, "https://empty.example");
  await write(pc, url);
  await expect(bubbles(phone)).toHaveCount(2);
  await expect(phone.getByRole("link").last()).toHaveText(url);

  const opened: string[] = [];
  const pages: Record<string, unknown> = { [url]: { title: "Marmalade", description: "Seville oranges & sugar" } };
  const app = await desktop(server, browser, (u) => (opened.push(u), pages[u] ?? null));
  for (const p of [pc, phone, app]) {
    await expect(p.getByRole("link").last()).toHaveText("MarmaladeSeville oranges & sugarmarmalade.example");
    await expect(p.getByRole("link").last()).toHaveAttribute("href", url);
    await expect(p.getByText("edited")).toHaveCount(0);
  }
  expect(server.disk().includes("Marmalade")).toBe(false);
  await pc.getByRole("link").last().click({ button: "right" });
  await expect(pc.getByRole("menuitem")).toHaveText(["Copy link", "Edit", "Select", "Delete"]);
  await pc.keyboard.press("Escape");

  // Sent while the app is open. Text around a link: no preview.
  pages["https://www.jam.example"] = { title: "Jam", description: "" };
  await write(pc, `read ${url}`);
  await write(pc, "www.jam.example");
  await expect(phone.getByRole("link").last()).toHaveText("Jamjam.example");
  await expect(bubbles(phone).nth(2)).toContainText(`read ${url}`);
  await pc.getByText("read", { exact: false }).last().click({ button: "right", position: { x: 20, y: 10 } });
  await expect(pc.getByRole("menuitem", { name: "Copy text" })).toBeVisible();
  await pc.keyboard.press("Escape");

  // Every page is opened once, also after the app starts again.
  await app.reload();
  await expect(app.getByRole("link").last()).toHaveText("Jamjam.example");
  await write(pc, "https://last.example");
  await expect.poll(() => opened).toEqual(["https://empty.example", url, "https://www.jam.example", "https://last.example"]);
});

test("pasted and dropped files arrive as an album and file cards", async ({ server, browser }) => {
  const [pc, phone] = [await server.device(browser), await server.device(browser)];
  await deliver(pc, "paste", ["png"]);
  await expect(pc.getByRole("button", { name: "Remove p0.png" })).toBeVisible();
  await write(pc, "a caption");
  await deliver(pc, "drop", ["png", "png", "png"]);
  await expect(pc.getByRole("button", { name: /^Remove/ })).toHaveCount(3);
  await pc.getByLabel("Note", { exact: true }).fill("three of them");
  await pc.getByRole("button", { name: "Save", exact: true }).click();
  await deliver(pc, "drop", ["html", "apk"]);
  await expect(pc.getByRole("button", { name: /^Remove/ })).toHaveCount(2);
  await pc.getByRole("button", { name: "Save", exact: true }).click();

  await expect(saved(pc)).toHaveCount(3);
  const captioned = pc.locator(".many:not(.bare)");
  await expect(captioned).toHaveCount(1);
  expect((await captioned.boundingBox())!.width).toBeGreaterThan(300);
  await expect(bubbles(phone)).toHaveCount(3);
  await expect(bubbles(phone).first()).toContainText("a caption");
  await expect(bubbles(phone).nth(2)).toContainText("app.apk");
  const pictures = phone.locator("article img");
  await expect(pictures).toHaveCount(4);
  for (const img of await pictures.all()) await expect.poll(() => img.evaluate((i: HTMLImageElement) => i.naturalWidth)).toBeGreaterThan(100);

  // The viewer shows the original, not the thumbnail.
  await phone.getByRole("button", { name: "Open p0.png" }).first().click();
  const full = phone.getByRole("dialog").locator('img[src^="blob:"]');
  await expect.poll(() => full.evaluate((i: HTMLImageElement) => i.naturalWidth)).toBe(1200);
  await phone.keyboard.press("ArrowRight");
  await phone.keyboard.press("Escape");
  await expect(phone.getByRole("dialog")).toHaveCount(0);

  // Deleting a message on one device removes it on the other.
  await bubbles(phone).nth(2).click({ button: "right" });
  await phone.getByRole("menuitem", { name: "Delete" }).click();
  await phone.getByRole("alertdialog").getByRole("button", { name: "Delete" }).click();
  await expect(bubbles(pc)).toHaveCount(2);
});

test("notes written offline survive a reload and are sent once", async ({ server, browser, browserName }) => {
  const [pc, phone] = [await server.device(browser), await server.device(browser)];
  await write(pc, "online");
  await expect(bubbles(phone)).toHaveCount(1);
  await pc.evaluate(() => navigator.serviceWorker.ready.then(() => new Promise((r) => setTimeout(r, 300))));
  await server.stop();
  await write(pc, "offline one");
  await write(pc, "offline two");
  await deliver(pc, "paste", ["png"]);
  await expect(pc.getByRole("button", { name: "Remove p0.png" })).toBeVisible();
  await write(pc, "offline picture");
  await expect(pc.getByTitle("Waiting to be saved")).toHaveCount(3);
  // Playwright's WebKit can't load a page from a service worker while the server is down.
  if (browserName === "chromium") {
    await pc.waitForTimeout(400);
    await pc.reload();
    await expect(bubbles(pc)).toHaveCount(4);
    await expect(pc.getByText(/Connecting|Offline/)).toBeVisible();
  }
  await server.start();
  await expect(bubbles(phone)).toHaveCount(4, { timeout: 15_000 });
  await expect(phone.locator("article .text")).toContainText(["online", "offline one", "offline two", "offline picture"]);
  await expect(saved(pc)).toHaveCount(4);
});

test("edit on one device while the other edits too", async ({ server, browser }) => {
  const [a, b] = [await server.device(browser), await server.device(browser)];
  await write(a, "draft");
  await expect(saved(a)).toHaveCount(1);
  await note(a).press("ArrowUp");
  await expect(note(a)).toHaveValue("draft");
  await note(a).fill("final `code`");
  await note(a).press("Enter");
  await expect(bubbles(b)).toContainText("final code");
  await expect(bubbles(b)).toContainText("edited");
  await expect(note(a)).toHaveValue("");
  await b.getByRole("button", { name: "Search" }).click();
  await b.getByRole("searchbox").fill("fin");
  await expect(b.locator(".results li")).toHaveCount(1);
  await b.locator(".results button").click();
  await expect(b.locator(".results")).toHaveCount(0);
});

test("search steps through the matches in the chat @phone", async ({ server, browser }, info) => {
  const special: Record<number, string> = { 0: `${"filler ".repeat(30)}Môj IBAN je tu`, 150: "iban two", 396: "IBANs three", 398: "liban is another word" };
  await server.seed(400, (i) => special[i] ?? `message ${i}.`);
  const page = await server.device(browser, info.project.use);
  await expect(page.getByText("message 399.")).toBeVisible();
  // Somewhere in the middle, where a jump could compete with keeping the position.
  await page.locator(".scroller").evaluate((l) => (l.scrollTop = -900));
  await page.getByRole("button", { name: "Search" }).click();
  const input = page.getByRole("searchbox");
  await input.fill("iban");
  const rows = page.locator(".results li button");
  await expect(rows).toHaveCount(3);
  await expect(rows.nth(2)).toContainText("…filler");
  await expect(rows.nth(2)).toContainText("Môj IBAN");
  const count = page.locator("header [role=status]");
  const marked = page.locator("mark");
  /** In view, and not under the list of matches. */
  const shown = (text: string) =>
    expect(async () => {
      const box = (await bubbles(page).getByText(text).boundingBox())!;
      const list = await page.locator(".results").boundingBox({ timeout: 50 }).catch(() => null);
      const composer = (await note(page).boundingBox())!;
      expect(box.y).toBeGreaterThanOrEqual(list ? list.y + list.height : 54);
      expect(box.y + box.height).toBeLessThanOrEqual(composer.y);
    }).toPass({ timeout: 5000 });
  await expect(count).toHaveText("1 of 3");
  await shown("IBANs three");
  await expect(page.getByRole("button", { name: "Newer match" })).toBeDisabled();
  await expect(marked).toHaveText(["IBAN"]);

  await page.getByRole("button", { name: "Older match" }).click();
  await expect(count).toHaveText("2 of 3");
  await shown("iban two");
  await input.press("ArrowDown");
  await expect(count).toHaveText("3 of 3");
  await shown("Môj IBAN");
  await input.press("Enter");
  await expect(rows).toHaveCount(0);
  await shown("Môj IBAN");
  await expect(marked).toHaveText(["IBAN"]);
  await expect(page.getByRole("button", { name: "Older match" })).toBeDisabled();
  await input.press("Shift+Enter");
  await expect(count).toHaveText("2 of 3");
  await shown("iban two");

  // Without diacritics, and back to the list by clicking the field.
  await input.fill("moj");
  await expect(count).toHaveText("1 of 1");
  await shown("Môj IBAN");
  await input.fill("nothing like this");
  await expect(page.getByText("Nothing found")).toBeVisible();
  await expect(count).toHaveCount(0);
  await page.getByRole("button", { name: "Close search" }).click();
  await expect(page.locator(".results")).toHaveCount(0);
  await expect(bubbles(page).getByText("Môj IBAN")).toBeInViewport();
});

for (const storage of [true, false]) {
  test(`search goes through all notes, ${storage ? "stored" : "without storage"}`, async ({ server, browser }) => {
    await server.seed(260, (i) => (i ? `same ${i}.` : "oldest same"));
    // Requests from a service worker can't be held back here.
    const context = await browser.newContext({ serviceWorkers: "block" });
    if (!storage) await context.addInitScript(() => Object.defineProperty(window, "indexedDB", { value: undefined }));
    let arrive = () => {};
    const arrived = new Promise<void>((r) => (arrive = r));
    await context.route("**/api/messages?before=*", async (route) => {
      await arrived;
      await route.continue();
    });
    const page = await context.newPage();
    await page.goto(server.url);
    await server.signIn(page);
    await expect(page.getByText("same 259.")).toBeVisible();
    await page.getByRole("button", { name: "Search" }).click();
    const input = page.getByRole("searchbox");
    const count = page.locator("header [role=status]");
    // While the older notes are on their way, it says so. Then it finds them by itself.
    await input.fill("oldest");
    await expect(page.getByText("Nothing found yet, older notes are still on their way")).toBeVisible();
    await input.fill("same");
    await expect(count).toHaveText("1 of 100+");
    await page.getByRole("button", { name: "Older match" }).click();
    arrive();
    await expect(count).toHaveText("2 of 260");
    await page.locator(".results").evaluate(async (l) => {
      for (let i = 0; i < 10; i++) {
        l.scrollTop = l.scrollHeight;
        await new Promise((r) => setTimeout(r, 50));
      }
    });
    await expect(page.locator(".results li")).toHaveCount(260);
    await page.locator(".results button").last().click();
    await expect(count).toHaveText("260 of 260");
    await expect(bubbles(page).getByText("oldest same")).toBeInViewport();

    // Also what the server doesn't have yet.
    await context.setOffline(true);
    await write(page, "unsent one");
    await input.fill("unsent");
    await expect(count).toHaveText("1 of 1");
  });
}

test("a deleted match leaves the search", async ({ server, browser }) => {
  await server.seed(3, (i) => `same ${i}.`);
  const page = await server.device(browser);
  await page.getByRole("button", { name: "Search" }).click();
  await page.getByRole("searchbox").fill("same");
  const count = page.locator("header [role=status]");
  await expect(count).toHaveText("1 of 3");
  await page.locator(".results button").nth(1).click();
  await expect(count).toHaveText("2 of 3");
  await bubbles(page).nth(1).click({ button: "right" });
  await page.getByText("Delete", { exact: true }).click();
  await page.locator("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(count).toHaveText("2 of 2");
});

test("search goes to a date", async ({ server, browser }) => {
  await server.seed(150);
  const page = await server.device(browser);
  await page.getByRole("button", { name: "Search" }).click();
  const today = await page.evaluate(() => new Date().toLocaleDateString("sv"));
  await page.getByLabel("Go to a date").fill(today);
  await expect(page.getByText("message 0.")).toBeInViewport();
  await page.getByLabel("Go to a date").fill("2001-01-01");
  await expect(page.getByText("message 0.")).toBeInViewport();
});

test("opens with the latest messages before anything is loaded", async ({ server, browser, browserName }) => {
  await server.seed(350, (i) => `message ${i}. ${"words ".repeat(i % 40)}`);
  const page = await server.device(browser);
  await expect(page.getByText("message 349.")).toBeVisible();
  // All of the history has to be on the device before the server is stopped.
  const complete = () =>
    page.evaluate(
      () =>
        new Promise((done) => {
          indexedDB.open("notegram").onsuccess = (e) => {
            const db = (e.target as IDBOpenDBRequest).result;
            db.transaction("meta").objectStore("meta").get("complete").onsuccess = (r) => (db.close(), done((r.target as IDBRequest).result));
          };
        }),
    );
  await expect.poll(complete).toBe(true);
  await page.waitForTimeout(300); // the snapshot for the next start is written a moment later
  if (browserName === "chromium") {
    await page.evaluate(() => navigator.serviceWorker.ready);
    await server.stop(); // nothing can come from the network now
  }
  const times: number[] = [];
  for (let i = 0; i < 5; i++) {
    await page.reload();
    await expect(page.getByText("message 349.")).toBeInViewport();
    times.push(await page.evaluate(() => performance.getEntriesByName("first-render")[0].startTime));
  }
  console.log(`messages rendered after ${times.map(Math.round).join(", ")} ms`);
  expect(Math.max(...times)).toBeLessThan(300);

  // The whole history is on the device and loads while scrolling up.
  const list = page.locator(".scroller");
  await expect(async () => {
    await list.evaluate((l) => l.scrollTo(0, -l.scrollHeight));
    await expect(page.getByText("message 0.")).toBeAttached({ timeout: 100 });
  }).toPass({ timeout: 10_000 });
});

test("a new note doesn't move what you are reading", async ({ server, browser }) => {
  await server.seed(80);
  const [a, b] = [await server.device(browser), await server.device(browser)];
  await expect(a.getByText("message 79.")).toBeVisible();
  await a.locator(".scroller").evaluate((l) => (l.scrollTop = -1200));
  await a.waitForTimeout(100);
  const top = () => a.getByText("message 50.").evaluate((e) => Math.round(e.getBoundingClientRect().top));
  const before = await top();
  await write(b, "new\nwith\nlines");
  await expect(bubbles(a)).toHaveCount(81);
  await a.waitForTimeout(100);
  expect(Math.abs((await top()) - before)).toBeLessThanOrEqual(1);
  await a.getByRole("button", { name: "Go to the newest message" }).click();
  await expect(a.getByText("with")).toBeInViewport();
});

test("a code from Settings signs in another device once", async ({ server, browser }) => {
  const local = await server.device(browser);
  await local.getByRole("button", { name: "Settings" }).click();
  await local.getByRole("button", { name: /^Devices/ }).click();
  await expect(local.getByText("only works on this computer")).toBeVisible();
  await expect(local.getByRole("button", { name: "Show code" })).toHaveCount(0);

  // A phone can't open localhost, so there is only a code at an address on the network.
  server.host = Object.values(networkInterfaces()).flat().find((i) => i!.family === "IPv4" && !i!.internal)!.address;
  const page = await server.device(browser);
  await page.getByRole("button", { name: "Settings" }).click();
  await page.getByRole("button", { name: /^Devices/ }).click();
  // Half of the code never leaves the page, so the test has to decide what is random.
  await page.evaluate(() => (crypto.getRandomValues = (a: any) => a.fill(7)));
  const [res] = await Promise.all([page.waitForResponse("**/api/pair"), page.getByRole("button", { name: "Show code" }).click()]);
  const code = `${(await res.json()).code}.${"07".repeat(32)}`;
  const drawn = renderSVG(`${server.url}/pair#${code}`, { border: 2 }).match(/ d="([^"]+)"/)![1];
  await expect(page.locator(".qr svg path").last()).toHaveAttribute("d", drawn);
  const phone = await (await browser.newContext()).newPage();
  await phone.goto(`${server.url}/pair#${code}`);
  await phone.getByRole("button", { name: "Sign in" }).click();
  await expect(note(phone)).toBeVisible();
  expect(new URL(phone.url()).pathname).toBe("/");
  // The computer notices, without being asked.
  await expect(page.getByRole("status").filter({ hasText: "is signed in" })).toBeInViewport();
  await expect(page.locator(".qr")).toHaveCount(0);
  await expect(page.getByRole("button", { name: /^Sign out ./ })).toHaveCount(2);
});

test("people, passwords and devices are managed in Settings @phone", async ({ server, browser }) => {
  const other = await server.device(browser);
  const page = await server.device(browser);
  const ask = page.getByRole("alertdialog");
  // What is said has to be readable, not hidden behind the open settings.
  const said = async (text: string) => {
    const toast = page.getByText(text);
    await expect(toast).toBeInViewport();
    expect(await toast.evaluate((t) => !!t.closest("dialog[open]"))).toBe(true);
  };
  await page.getByRole("button", { name: "Settings" }).click();

  await page.getByRole("button", { name: "People" }).click();
  await page.getByRole("button", { name: "Add person" }).click();
  await page.getByLabel("Name").fill("Jana");
  await page.getByLabel("Password, at least").fill("password2");
  await page.getByRole("button", { name: "Add person" }).click();
  await said("Added Jana");
  await page.getByRole("button", { name: "Remove Jana" }).click();
  await ask.getByRole("button", { name: "Cancel" }).click();
  await expect(page.getByText("Jana", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Remove Jana" }).click();
  await ask.getByRole("button", { name: "Remove" }).click();
  await expect(page.getByText("Jana", { exact: true })).toHaveCount(0);

  await page.getByRole("button", { name: "Back" }).click();
  await page.getByRole("button", { name: "Change password" }).click();
  await page.getByLabel("Current password").fill("wrong");
  await page.getByLabel("New password").fill("password3");
  await page.getByRole("button", { name: "Change password" }).click();
  await expect(page.getByRole("alert")).toHaveText("The current password is wrong");
  await expect(page.getByRole("alert")).toBeInViewport();
  await page.getByRole("button", { name: "Back" }).click();
  await expect(page.getByRole("alert")).toHaveCount(0);

  await page.getByRole("button", { name: /^Devices/ }).click();
  await page.getByRole("button", { name: /^Sign out ./ }).click();
  await page.keyboard.press("Escape"); // only closes the question
  await page.getByRole("button", { name: /^Sign out ./ }).click();
  await ask.getByRole("button", { name: "Sign out" }).click();
  await expect(other.getByRole("button", { name: "Sign in" })).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("dialog")).toHaveCount(0);
});

test("text and files from the share menu land in the composer", async ({ server, browser, browserName }) => {
  test.skip(browserName !== "chromium", "only Chromium has share targets");
  const page = await server.device(browser);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.evaluate(async () => {
    const form = new FormData();
    form.set("text", "shared text");
    form.append("files", new File(["x"], "shared.txt", { type: "text/plain" }));
    await fetch("/share", { method: "POST", body: form });
  });
  await page.reload();
  await expect(note(page)).toHaveValue("shared text");
  await expect(page.getByRole("button", { name: "Remove shared.txt" })).toBeVisible();
});
