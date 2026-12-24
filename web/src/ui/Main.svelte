<script lang="ts">
  import { onMount, tick, untrack } from "svelte";
  import { isVisual } from "../lib/media";
  import { copy } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { remove } from "../lib/sync";
  import { matcher, matches } from "../lib/text";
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
  /** The match being shown, 0 is the newest. */
  let at = $state(0);
  /** The list of matches is open. */
  let listing = $state(false);
  let input = $state<HTMLInputElement>();
  let panel = $state<HTMLElement>();
  let list = $state<HTMLElement>();
  /** How many matches are in the list. More of them follow when it's scrolled. */
  let rows = $state(100);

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
    const reading = document.elementsFromPoint(scroller.clientWidth / 2, scroller.getBoundingClientRect().top + 80).find((e) => e.matches("article, section"));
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

  /* ---------- Search ---------- */

  /** The matches as they are on this device now: with unsent edits, and without the deleted ones. */
  const found = $derived.by(() => {
    if (!results) return [];
    const here = new Map(store.visible.map((m) => [m.id, m]));
    const oldest = store.messages[0]?.created_at ?? Infinity;
    return results.flatMap((m) => here.get(m.id) ?? (m.created_at < oldest ? m : []));
  });
  const index = $derived(Math.min(at, found.length - 1));
  const current = $derived<Message | undefined>(found[index]);

  let asked = 0;
  let shown = "";
  $effect(() => {
    const q = query.trim();
    const mine = ++asked;
    void store.complete; // searches again when the last of the older notes arrives
    if (!q) return void (results = null);
    const timer = setTimeout(async () => {
      // ponytail: reads all notes for every search. Keep an index if someone has enough of them to notice.
      const all = await store.all();
      if (mine !== asked) return;
      const fits = matcher(q);
      const reading = q === shown && results ? current?.id : undefined;
      results = all.filter((m) => fits(text(m))).reverse();
      shown = q;
      const same = found.findIndex((m) => m.id === reading);
      if (same >= 0) return void (at = same);
      rows = 100;
      void go(0);
    }, 150);
    return () => clearTimeout(timer);
  });

  const text = (m: Message) =>
    [m.preview?.title, m.preview?.description, m.body, ...m.files.map((f) => f.name)].filter(Boolean).join(" ").replace(/\s+/g, " ");
  function shortDate(at: number) {
    const d = new Date(at);
    return d.toDateString() === new Date().toDateString()
      ? d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })
      : d.toLocaleDateString([], { dateStyle: "short" });
  }
  /** One line that starts shortly before the match. */
  function snippet(m: Message) {
    const s = text(m);
    const from = (matches(s, query)[0]?.[0] ?? 0) - 24;
    return from > 0 ? "…" + s.slice(s.indexOf(" ", from) + 1, from + 240) : s.slice(0, 240);
  }

  /** Shows a match in the chat. Higher numbers are older. */
  async function go(to: number) {
    if (!found[to]) return;
    at = to;
    const m = found[to];
    await tick();
    list?.children[to]?.scrollIntoView({ block: "nearest" });
    if (!(await reach(m.created_at))) return;
    const el = document.getElementById(`m-${m.id}`);
    if (!el) return;
    // In the middle of what the list of matches leaves free. In a long note, the match itself is what counts.
    const room = scroller.clientHeight - (panel?.offsetHeight ?? 0);
    const box = ((el.offsetHeight > room && el.querySelector("mark")) || el).getBoundingClientRect();
    scroller.scrollTop += box.top - (scroller.getBoundingClientRect().bottom - room) - Math.max(8, (room - box.height) / 2);
    flash(m.id);
  }

  let jumps = 0;
  /** Loads the history back to a moment. False if another jump started in the meantime. */
  async function reach(time: number) {
    const mine = ++jumps;
    // ponytail: renders everything down to the match. Virtualise the list if histories get huge.
    while (mine === jumps && !store.atStart && store.messages[0]?.created_at >= time) await store.loadOlder(time);
    await tick();
    return mine === jumps;
  }

  let flashing = 0;
  function flash(id: string) {
    ui.highlight = id;
    clearTimeout(flashing);
    flashing = window.setTimeout(() => (ui.highlight = ""), 1700);
  }

  async function goToDay(value: string) {
    const time = new Date(`${value}T00:00`).getTime();
    if (!value || Number.isNaN(time)) return;
    if (!(await reach(time))) return;
    const m = store.visible.find((m) => m.created_at >= time) ?? store.visible.at(-1);
    if (m) document.getElementById(`m-${m.id}`)?.closest("section")?.scrollIntoView({ block: "start" });
  }

  function pick(i: number) {
    listing = false;
    if (matchMedia("(pointer: coarse)").matches) input?.blur(); // the keyboard would cover the note
    void go(i);
  }

  function searchKey(e: KeyboardEvent) {
    if (e.isComposing || !["Enter", "ArrowUp", "ArrowDown"].includes(e.key)) return;
    e.preventDefault();
    if (e.key !== "Enter") {
      // Through the list, where the older ones are lower.
      listing = true;
      void go(index + (e.key === "ArrowDown" ? 1 : -1));
    } else if (listing) pick(index);
    else void go(index + (e.shiftKey ? -1 : 1));
  }

  function closeSearch() {
    searching = false;
    query = "";
    results = null;
    jumps++;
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
      input?.select();
    } else if (e.key === "Escape") {
      if (ui.selected.size) ui.selected = new Set();
      else if (searching) closeSearch();
    }
  }

  // Not when it comes back after a selection was cancelled.
  const focus = (el: HTMLInputElement) => void (query || el.focus());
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
      <input
        class="field" type="search" enterkeyhint="search" placeholder="Search messages and files"
        bind:this={input} bind:value={query} {@attach focus}
        oninput={() => (listing = true)} onclick={() => (listing = true)} onkeydown={searchKey}
      />
      {#if found.length}
        <button class="icon-button" aria-label="Older match" disabled={index >= found.length - 1} onclick={() => go(index + 1)}><Icon name="older" /></button>
        <span class="count" role="status">{index + 1} of {found.length}{store.complete ? "" : "+"}</span>
        <button class="icon-button" aria-label="Newer match" disabled={index <= 0} onclick={() => go(index - 1)}><Icon name="newer" /></button>
      {/if}
      <label class={["icon-button", "calendar", { spare: found.length }]}>
        <Icon name="calendar" />
        <input
          type="date" aria-label="Go to a date" title="Go to a date" onchange={(e) => goToDay(e.currentTarget.value)}
          onclick={(e) => { listing = false; try { e.currentTarget.showPicker(); } catch { /* the browser opens it by itself */ } }}
        />
      </label>
    {:else}
      <h1 class="brand"><img src="/icon.svg" alt="" width="30" height="30" />Notegram{#if !store.online}<small role="status">{navigator.onLine ? "Connecting…" : "Offline"}</small>{/if}</h1>
      <button class="icon-button" aria-label="Search" onclick={() => (searching = true)}><Icon name="search" /></button>
      <button class="icon-button" aria-label="Settings" onclick={() => (ui.settings = true)}><Icon name="settings" /></button>
    {/if}
  </div>
</header>

<div class="stage">
  <div class="scroller" bind:this={scroller} {onscroll}>
    <div class="column list">
      <!-- With the list of matches open, there is room to bring even the oldest note out from under it. -->
      <div bind:this={top} style:height={results && listing ? "45vh" : null}></div>
      {#if !store.visible.length}
        <p class="empty">{store.online || store.me ? "Write something down, or drop a file here. It shows up on all your devices." : ""}</p>
      {/if}
      {#each days as day (day.key)}
        <section>
          <h2><span>{label(day.at)}</span></h2>
          {#each day.messages as m (m.id)}<Bubble message={m} search={m.id === current?.id ? query : ""} />{/each}
        </section>
      {/each}
    </div>
  </div>
  {#if results && listing}
    <div class="column results" bind:this={panel} onscroll={() => panel!.scrollHeight - panel!.scrollTop < panel!.clientHeight + 600 && rows < found.length && (rows += 100)}>
      {#if found.length}
        <ul aria-label="Matches" bind:this={list}>
          {#each found.slice(0, Math.max(rows, index + 2)) as m, i (m.id)}
            <li>
              <button aria-current={i === index} title={text(m).slice(0, 600)} onclick={() => pick(i)}>
                <span>{snippet(m)}</span><time datetime={new Date(m.created_at).toISOString()}>{shortDate(m.created_at)}</time>
              </button>
            </li>
          {/each}
        </ul>
      {/if}
      {#if !store.complete}
        <p>{found.length ? "Older" : "Nothing found yet, older"} notes are still on their way to this device.</p>
      {:else if !found.length}
        <p>Nothing found</p>
      {/if}
    </div>
  {/if}
  {#if away}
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
  .list { margin: 0 auto auto; padding: 8px 0; }
  h2 { position: sticky; top: 6px; z-index: 1; margin: 10px 0 6px; font-size: 13px; font-weight: 550; text-align: center; pointer-events: none; }
  h2 span { display: inline-block; padding: 3px 11px; border-radius: 12px; background: rgb(60 74 80 / 0.72); color: #fff; }
  .field { flex: 1; min-width: 0; }
  .icon-button:disabled { opacity: 0.35; cursor: default; background: none; }
  .count { flex: none; font-size: 14px; color: var(--quiet); font-variant-numeric: tabular-nums; white-space: nowrap; }
  .calendar { position: relative; overflow: hidden; }
  .calendar:focus-within { outline: 2px solid var(--link); outline-offset: -2px; }
  /* The browser's own date field, invisible over the icon. */
  .calendar input { position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer; }
  .calendar input::-webkit-calendar-picker-indicator { position: absolute; inset: 0; width: 100%; height: 100%; cursor: pointer; }
  .results { position: absolute; z-index: 2; inset: 0 0 auto; max-height: 45%; overflow: hidden auto; overscroll-behavior: contain; background: var(--bar); border-radius: 0 0 14px 14px; box-shadow: 0 6px 18px rgb(0 0 0 / 0.18); }
  .results ul { margin: 0; padding: 0; list-style: none; }
  .results li + li { border-top: 1px solid var(--line); }
  .results button { display: flex; align-items: baseline; gap: 14px; width: 100%; min-height: 46px; padding: 11px 16px; text-align: left; }
  .results button:focus-visible { outline-offset: -2px; }
  .results button span { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .results time { flex: none; font-size: 13px; color: var(--quiet); }
  .results [aria-current="true"] { background: color-mix(in srgb, var(--marigold) 26%, transparent); }
  .results p { margin: 0; padding: 14px 16px; color: var(--quiet); }
  @media (hover: hover) { .results button:not([aria-current="true"]):hover { background: var(--field); } }
  /* A phone has room for the date only until something is found. */
  @media (max-width: 480px) { .spare { display: none; } }
  .empty { margin: 30vh auto 0; max-width: 30ch; text-align: center; color: var(--quiet); }
  .jump { position: absolute; right: 14px; bottom: 12px; background: var(--bar); box-shadow: 0 1px 4px rgb(0 0 0 / 0.25); }
</style>
