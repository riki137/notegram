import { mount } from "svelte";
import "./app.css";
import { isDesktop } from "./lib/api";
import { store } from "./lib/store.svelte";
import App from "./ui/App.svelte";

store.boot();
mount(App, { target: document.getElementById("app")! });
performance.mark("first-render");
// Two frames later the first one has been painted.
if (isDesktop) requestAnimationFrame(() => requestAnimationFrame(() => (window as any).__TAURI__.core.invoke("ready")));

// iOS slides the page up under the keyboard instead of resizing it. Follow the visible part.
const view = window.visualViewport;
if (view && CSS.supports("-webkit-touch-callout", "none")) {
  const fit = () => {
    document.documentElement.style.setProperty("--height", `${view.height}px`);
    document.documentElement.classList.toggle("keyboard", view.height < innerHeight - 100);
    scrollTo(0, 0);
  };
  view.addEventListener("resize", fit);
  view.addEventListener("scroll", fit);
}

if (import.meta.env.PROD && !isDesktop && "serviceWorker" in navigator) {
  void navigator.serviceWorker.register("/sw.js").then((reg) => {
    // A new version takes over while the app is in the background, never under your hands.
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) return void reg.update().catch(() => {});
      const draft = localStorage.getItem("draft");
      if (reg.waiting && !draft && !store.outbox.length) {
        navigator.serviceWorker.addEventListener("controllerchange", () => document.hidden && location.reload(), { once: true });
        reg.waiting.postMessage("activate");
      }
    });
  });
}
