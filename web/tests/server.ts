import { test as base, type Browser, type Page } from "@playwright/test";
import { spawn, type ChildProcess } from "node:child_process";
import { existsSync, mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";

const build = (kind: string) => join(import.meta.dirname, "../../server/target", kind, "notegram");
const binary = [build("debug"), build("release")].find(existsSync)!;

/** A real server with its own empty database, for one test. */
export class Server {
  dir = mkdtempSync(join(tmpdir(), "notegram-web-"));
  host = "localhost";
  port = 0;
  child?: ChildProcess;
  get url() {
    return `http://${this.host}:${this.port}`;
  }
  async start() {
    this.port ||= await new Promise<number>((resolve) => {
      const s = createServer().listen(0, () => {
        const { port } = s.address() as { port: number };
        s.close(() => resolve(port));
      });
    });
    const env = { ...process.env, NOTEGRAM_DATA: this.dir, NOTEGRAM_PORT: `${this.port}`, NOTEGRAM_USER: "me", NOTEGRAM_PASSWORD: "password1", NOTEGRAM_PREVIEW_PRIVATE: "1" };
    this.child = spawn(binary, { env, stdio: "ignore" });
    while (!(await fetch(`${this.url}/api/status`).then((r) => r.ok, () => false))) await new Promise((r) => setTimeout(r, 20));
  }
  async stop() {
    const { child } = this;
    this.child = undefined;
    if (!child) return;
    const gone = new Promise((r) => child.once("exit", r));
    child.kill("SIGKILL");
    await gone;
  }
  /** Another device, signed in. */
  async device(browser: Browser, options = {}): Promise<Page> {
    const context = await browser.newContext(options);
    const page = await context.newPage();
    await page.goto(this.url);
    await page.getByLabel("Name").fill("me");
    await page.getByLabel("Password").fill("password1");
    await page.getByRole("button", { name: "Sign in" }).click();
    await page.getByLabel("Note", { exact: true }).waitFor();
    return page;
  }
  /** Adds messages without a browser. */
  async seed(count: number, body = (i: number) => `message ${i}.`) {
    const json = { "Content-Type": "application/json" };
    const login = await fetch(`${this.url}/api/login`, { method: "POST", headers: json, body: JSON.stringify({ name: "me", password: "password1", native: true }) });
    const { token } = await login.json();
    for (let i = 0; i < count; i++) {
      const id = crypto.randomUUID();
      await fetch(`${this.url}/api/messages/${id}`, { method: "PUT", headers: { ...json, Authorization: `Bearer ${token}` }, body: JSON.stringify({ body: body(i) }) });
    }
  }
}

export const test = base.extend<{ server: Server }>({
  server: async ({}, use) => {
    const server = new Server();
    await server.start();
    await use(server);
    await server.stop();
    rmSync(server.dir, { recursive: true, force: true });
  },
});
