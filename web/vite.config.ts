import { svelte } from "@sveltejs/vite-plugin-svelte";
import { createHash } from "node:crypto";
import { readdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { gzipSync } from "node:zlib";
import { defineConfig, type Plugin } from "vite";

/** Fills in the service worker's file list and adds .gz twins, which the server sends as they are. */
function finish(): Plugin {
  return {
    name: "finish",
    apply: "build",
    closeBundle() {
      const dist = join(import.meta.dirname, "dist");
      const files = readdirSync(dist, { recursive: true, withFileTypes: true })
        .filter((f) => f.isFile())
        .map((f) => join(f.parentPath, f.name).slice(dist.length + 1));
      const shell = files.filter((f) => f !== "sw.js" && !/emoji.*\.json$|icon-|\.map$/.test(f));
      const hash = createHash("sha256");
      for (const f of shell.sort()) hash.update(f).update(readFileSync(join(dist, f)));
      const list = shell.map((f) => (f === "index.html" ? "/" : `/${f}`));
      const sw = readFileSync(join(dist, "sw.js"), "utf8")
        .replace("__VERSION__", hash.digest("hex").slice(0, 12))
        .replace('"__FILES__"', JSON.stringify(list));
      writeFileSync(join(dist, "sw.js"), sw);
      for (const f of files.filter((f) => /\.(js|css|html|json|svg|webmanifest)$/.test(f))) {
        writeFileSync(join(dist, `${f}.gz`), gzipSync(readFileSync(join(dist, f)), { level: 9 }));
      }
    },
  };
}

export default defineConfig({
  plugins: [svelte(), finish()],
  build: { target: ["chrome111", "safari16.4", "firefox114"], modulePreload: { polyfill: false } },
  server: { proxy: { "/api": "http://localhost:8080", "/files": "http://localhost:8080", "/thumbs": "http://localhost:8080" } },
});
