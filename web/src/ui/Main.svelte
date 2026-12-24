<script lang="ts">
  import { onMount, tick, untrack } from "svelte";
  import { api } from "../lib/api";
  import { isVisual } from "../lib/media";
  import { copy } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { remove } from "../lib/sync";
  import type { Message } from "../lib/types";
  import { ui } from "../lib/ui.svelte";
  import Bubble from "./Bubble.svelte";
  import Composer from "./Composer.svelte";
  import Icon from "./Icon.svelte";
  import Menu from "./Menu.svelte";

  let { signedOut }: { signedOut: () => void } = $props();

  let scroller: HTMLElement;
  let top: HTMLElement;
  let away = $state(false);
  let searching = $state(false);
  let query = $state("");
  let results = $state.raw<Message[] | null>(null);
  let searchFailed = $state(false);

  const days = $derived.by(() => {
    const groups: { key: string; at: number; messages: Message[] }[] = [];
    for (const m of store.visible) {
      const key = new Date(m.created_at).toDateString();
      if (groups.at(-1)?.key !== key) groups.push({ key, at: m.created_at, messages: [] });
      groups.at(-1)!.messages.push(m);
    }
    return groups;
  });

  function label(at: number) {
    const d = new Date(at);
    const days = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(at).setHours(0, 0, 0, 0)) / 864e5);
    if (days === 0) return "Today";
    if (days === 1) return "Yesterday";
    const year = d.getFullYear() === new Date().getFullYear() ? undefined : ("numeric" as const);
    return d.toLocaleDateString([], { day: "numeric", month: "long", year });
  }

  // The list is laid out from the bottom (column-reverse), so it opens at the newest message without scrolling.
  const toBottom = (smooth = false) => scroller.scrollTo({ top: 0, behavior: smooth ? "smooth" : "instant" });
  const onscroll = () => (away = scroller.scrollTop < -300);

  // Your own new message always scrolls into view. One from another device doesn't move what you are reading.
  let lastSent = untrack(() => store.outbox.at(-1)?.n ?? 0);
  $effect.pre(() => {
    const newest = store.visible.at(-1);
    const sent = store.outbox.findLast((o) => o.kind === "create")?.n ?? 0;
    if (!scroller || !newest) return;
    if (sent > lastSent) {
      lastSent = sent;
      void tick().then(() => toBottom());
      return;
    }
    if (scroller.scrollTop > -40) return;
    const reading = document.elementFromPoint(scroller.clientWidth / 2, scroller.getBoundingClientRect().top + 80)?.closest("article, section");
    const before = reading?.getBoundingClientRect().top;
    void tick().then(() => {
      if (reading?.isConnected) scroller.scrollTop += reading.getBoundingClientRect().top - before!;
    });
  });

  onMount(() => {
    const seen = new IntersectionObserver((e) => e.some((x) => x.isIntersecting) && void more(), { root: scroller, rootMargin: "1200px" });
    seen.observe(top);
    return () => seen.disconnect();
  });
  async function more() {
    const count = store.messages.length;
    await store.loadOlder();
    await tick();
    // Still near the top after loading a page: the observer won't fire again by itself.
    if (store.messages.length > count && top.getBoundingClientRect().bottom > scroller.getBoundingClientRect().top - 1200) void more();
  }

  let asked = 0;
  $effect(() => {
    const q = query.trim();
    const mine = ++asked;
    if (!q) return void (results = null);
    const timer = setTimeout(async () => {
      try {
        const found = await api<{ messages: Message[] }>("GET", `/api/messages?q=${encodeURIComponent(q)}`);
        if (mine === asked) [results, searchFailed] = [found.messages, false];
      } catch {
        if (mine === asked) [results, searchFailed] = [[], true];
      }
    }, 150);
    return () => clearTimeout(timer);
  });

  function closeSearch() {
    searching = false;
    query = "";
  }

  async function jump(m: Message) {
    closeSearch();
    // ponytail: renders everything down to the match. Virtualise the list if histories get huge.
    while (!store.atStart && store.messages[0]?.created_at > m.created_at) await store.loadOlder();
    await tick();
    document.getElementById(`m-${m.id}`)?.scrollIntoView({ block: "center" });
    ui.highlight = m.id;
    setTimeout(() => (ui.highlight = ""), 1700);
  }

  const selected = $derived(store.visible.filter((m) => ui.selected.has(m.id)));
  async function copySelected() {
    await copy(selected.map((m) => m.body).filter(Boolean).join("\n\n"));
    ui.selected = new Set();
    ui.say("Copied");
  }
  async function deleteSelected() {
    const messages = selected;
    const n = messages.length;
    if (!(await ui.ask(n === 1 ? "Delete this message on all your devices?" : `Delete ${n} messages on all your devices?`, "Delete"))) return;
    for (const m of messages) remove(m.id);
    ui.selected = new Set();
  }

  function onkeydown(e: KeyboardEvent) {
    if (document.querySelector("dialog[open]") || ui.menu) return;
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "f") {
      e.preventDefault();
      searching = true;
    } else if (e.key === "Escape") {
      if (ui.selected.size) ui.selected = new Set();
      else if (searching) closeSearch();
    }
  }

  const focus = (el: HTMLInputElement) => el.focus();
  const gallery = $derived(ui.viewing ? store.visible.flatMap((m) => (m.id && !store.pending(m.id) ? m.files.filter(isVisual) : [])) : []);
</script>

<svelte:window {onkeydown} />

<header>
  <div class="column">
    {#if ui.selected.size}
      <button class="icon-button" aria-label="Cancel selection" onclick={() => (ui.selected = new Set())}><Icon name="close" /></button>
      <h1>{ui.selected.size} selected</h1>
      <button class="icon-button" aria-label="Copy text" onclick={copySelected}><Icon name="copy" /></button>
      <button class="icon-button" aria-label="Delete" onclick={deleteSelected}><Icon name="trash" /></button>
    {:else if searching}
      <button class="icon-button" aria-label="Close search" onclick={closeSearch}><Icon name="back" /></button>
      <input class="field" type="search" placeholder="Search messages and files" bind:value={query} {@attach focus} />
    {:else}
      <h1 class="brand"><img src="/icon.svg" alt="" width="30" height="30" />Notegram{#if !store.online}<small role="status">{navigator.onLine ? "Connecting…" : "Offline"}</small>{/if}</h1>
      <button class="icon-button" aria-label="Search" onclick={() => (searching = true)}><Icon name="search" /></button>
      <button class="icon-button" aria-label="Settings" onclick={() => (ui.settings = true)}><Icon name="settings" /></button>
    {/if}
  </div>
</header>

<div class="stage">
  <div class="scroller" bind:this={scroller} {onscroll} hidden={!!results}>
    <div class="column list">
      <div bind:this={top}></div>
      {#if !store.visible.length}
        <p class="empty">{store.online || store.me ? "Write something down, or drop a file here. It shows up on all your devices." : ""}</p>
      {/if}
      {#each days as day (day.key)}
        <section>
          <h2><span>{label(day.at)}</span></h2>
          {#each day.messages as m (m.id)}<Bubble message={m} />{/each}
        </section>
      {/each}
    </div>
  </div>
  {#if results}
    <div class="scroller results">
      <div class="column list">
        {#each results as m (m.id)}
          <h2><span>{label(m.created_at)}</span></h2>
          <Bubble message={m} onpick={() => jump(m)} />
        {:else}
          <p class="empty">{searchFailed ? "Search needs a connection to the server." : "Nothing found"}</p>
        {/each}
      </div>
    </div>
  {/if}
  {#if away && !results}
    <button class="icon-button jump" aria-label="Go to the newest message" onclick={() => toBottom(true)}><Icon name="down" /></button>
  {/if}
</div>

<Composer />
{#if ui.menu}<Menu {...ui.menu} />{/if}
{#if ui.viewing}{#await import("./Viewer.svelte") then { default: Viewer }}<Viewer files={gallery} />{/await}{/if}
{#if ui.settings}{#await import("./Settings.svelte") then { default: Settings }}<Settings {signedOut} />{/await}{/if}

<style>
  .column { width: 100%; max-width: 760px; margin: 0 auto; }
  header { flex: none; background: var(--bar); padding-top: env(safe-area-inset-top); z-index: 2; }
  header .column { display: flex; align-items: center; min-height: 54px; padding: 0 6px; }
  h1 { flex: 1; margin: 0; padding-left: 10px; font-size: 18px; font-weight: 650; }
  .brand { display: flex; align-items: center; gap: 10px; padding-left: 8px; }
  /* Only worth mentioning when it takes a while. */
  h1 small { font-size: 14px; font-weight: 400; color: var(--quiet); animation: appear 0.2s 1s both; }
  @keyframes appear { from { opacity: 0; } }
  .stage { flex: 1; min-height: 0; position: relative; background: var(--canvas); overflow: hidden; }
  /* Five staff lines, the one decoration in the app. */
  .stage::before {
    content: ""; position: absolute; inset: 0; background: var(--staff);
    mask: url("/staff.svg") center/cover no-repeat;
  }
  .scroller { position: absolute; inset: 0; overflow: hidden auto; display: flex; flex-direction: column-reverse; overscroll-behavior: contain; }
  .scroller[hidden] { visibility: hidden; }
  .results { flex-direction: column; }
  .list { margin: 0 auto; padding: 8px 0; }
  .scroller:not(.results) .list { margin-bottom: auto; }
  h2 { position: sticky; top: 6px; z-index: 1; margin: 10px 0 6px; font-size: 13px; font-weight: 550; text-align: center; pointer-events: none; }
  h2 span { display: inline-block; padding: 3px 11px; border-radius: 12px; background: rgb(60 74 80 / 0.72); color: #fff; }
  .results h2 { position: static; }
  .empty { margin: 30vh auto 0; max-width: 30ch; text-align: center; color: var(--quiet); }
  .jump { position: absolute; right: 14px; bottom: 12px; background: var(--bar); box-shadow: 0 1px 4px rgb(0 0 0 / 0.25); }
</style>
