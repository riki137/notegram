import { test as base, type Browser, type Page } from "@playwright/test";
import { spawn, type ChildProcess } from "node:child_process";
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fromPassword, newKey, Notes, unwrapKey, wrapKey } from "../src/lib/crypto";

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
  /** Without an account from the environment, for a database that already has one. */
  account = true;
  async start() {
    this.port ||= await new Promise<number>((resolve) => {
      const s = createServer().listen(0, () => {
        const { port } = s.address() as { port: number };
        s.close(() => resolve(port));
      });
    });
    const env = { ...process.env, NOTEGRAM_DATA: this.dir, NOTEGRAM_PORT: `${this.port}`, ...(this.account && { NOTEGRAM_USER: "me", NOTEGRAM_PASSWORD: "password1" }) };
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
  /** Runs a command next to the server, like `docker exec`. */
  async command(args: string[], input: string) {
    const child = spawn(binary, args, { env: { ...process.env, NOTEGRAM_DATA: this.dir }, stdio: ["pipe", "ignore", "inherit"] });
    child.stdin.end(input);
    return new Promise((r) => child.once("exit", r));
  }
  /** Everything the server has on its disk. */
  disk() {
    const files = readdirSync(this.dir, { recursive: true, withFileTypes: true }).filter((f) => f.isFile());
    return Buffer.concat(files.map((f) => readFileSync(join(f.parentPath, f.name))));
  }
  /** Another device, signed in. */
  async device(browser: Browser, options = {}): Promise<Page> {
    const page = await (await browser.newContext(options)).newPage();
    await page.goto(this.url);
    await this.signIn(page);
    await page.getByLabel("Note", { exact: true }).waitFor();
    return page;
  }
  async signIn(page: Page, password = "password1") {
    await page.getByLabel("Name").fill("me");
    await page.getByLabel("Password").fill(password);
    await page.getByRole("button", { name: "Sign in" }).click();
  }
  /** Adds messages without a browser. */
  async seed(count: number, body = (i: number) => `message ${i}.`) {
    let token = "";
    const call = async (method: string, path: string, body?: object) => {
      const headers = { "Content-Type": "application/json", ...(token && { Authorization: `Bearer ${token}` }) };
      const res = await fetch(this.url + path, { method, headers, body: body && JSON.stringify(body) });
      return res.status === 204 ? null : res.json();
    };
    const { auth, wrap } = await fromPassword((await call("GET", "/api/status")).id, "me", "password1");
    const session = await call("POST", "/api/login", { name: "me", auth, native: true });
    token = session.token;
    const key = session.key ? unwrapKey(wrap, session.key) : newKey();
    if (!session.key) await call("PUT", "/api/key", { key: wrapKey(wrap, key) });
    const notes = new Notes(key);
    for (let i = 0; i < count; i++) {
      const id = crypto.randomUUID();
      await call("PUT", `/api/messages/${id}`, { data: notes.seal(id, { body: body(i), files: [] }) });
    }
  }
}

export const test = base.extend<{ server: Server }>({
  server: async ({ browser }, use) => {
    const server = new Server();
    await server.start();
    await use(server);
    // Otherwise the next failure in this browser shows a page of this test.
    await Promise.all(browser.contexts().map((c) => c.close()));
    await server.stop();
    rmSync(server.dir, { recursive: true, force: true });
  },
});
