<script lang="ts">
  import { fileUrl } from "../lib/api";
  import { formatSize, isVisual } from "../lib/media";
  import { canOpen, open, openLink, save } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { retry } from "../lib/sync";
  import { isBigEmoji, parse, split } from "../lib/text";
  import type { FileInfo, Message } from "../lib/types";
  import { ui } from "../lib/ui.svelte";
  import Icon from "./Icon.svelte";
  import Picture from "./Picture.svelte";

  /** `search` is set on the match that the search is showing. */
  let { message: m, search = "" }: { message: Message; search?: string } = $props();

  const visuals = $derived(m.files.filter(isVisual));
  const others = $derived(m.files.filter((f) => !isVisual(f)));
  const parts = $derived(parse(m.body));
  const preview = $derived(m.preview);
  const big = $derived(!m.files.length && isBigEmoji(m.body));
  const op = $derived(store.pending(m.id));
  const selecting = $derived(ui.selected.size > 0);
  const time = $derived(new Date(m.created_at).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }));

  function menu(e: { clientX: number; clientY: number; target: EventTarget | null }) {
    const id = (e.target as Element).closest?.<HTMLElement>("[data-file]")?.dataset.file;
    ui.menu = { message: m, file: m.files.find((f) => f.id === id), x: e.clientX, y: e.clientY };
  }

  // iOS has no contextmenu event for a long press.
  let hold = 0;
  let held = false;
  function touchstart(e: TouchEvent) {
    held = false;
    if (e.touches.length > 1 || selecting) return;
    const { clientX, clientY, target } = e.touches[0];
    hold = window.setTimeout(() => {
      held = true;
      menu({ clientX, clientY, target });
    }, 420);
  }
  const cancel = () => clearTimeout(hold);

  // Browsers on a Mac select the word under a right click, so only text selected before the click counts.
  let selection = "";

  function clickCapture(e: MouseEvent) {
    if (!selecting && !held) return;
    e.preventDefault();
    e.stopPropagation();
    if (held) held = false;
    else ui.toggle(m.id);
  }

  /** Upload progress, then the file's extension. */
  function badge(f: FileInfo) {
    const part = store.progress[f.id] ?? 1;
    return part < 1 ? `${Math.floor(part * 100)}%` : f.name.split(".").at(-1)!.slice(0, 4).toLowerCase();
  }

  function openFile(f: FileInfo) {
    if (store.progress[f.id] === undefined && !op) void open(f);
  }
</script>

{#snippet marked(text: string)}{#each split(text, search) as piece, i}{#if i % 2}<mark>{piece}</mark>{:else}{piece}{/if}{/each}{/snippet}

<!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
<article
  id="m-{m.id}"
  class={{ selected: ui.selected.has(m.id), flash: ui.highlight === m.id, selecting }}
  onclickcapture={clickCapture}
  onpointerdown={() => (selection = String(getSelection()))}
  oncontextmenu={(e) => {
    // Keep the browser's own menu for selected text and links, except a preview, which fills the whole note.
    if ((e.target as Element).closest("a[href]:not(.preview)") || selection) return;
    e.preventDefault();
    getSelection()?.removeAllRanges();
    cancel();
    if (!selecting) menu(e);
  }}
  ontouchstart={touchstart}
  ontouchmove={cancel}
  ontouchend={(e) => { cancel(); if (held) e.preventDefault(); }}
  ontouchcancel={cancel}
>
  <button class="more" aria-label="Message options" onclick={(e) => { const r = e.currentTarget.getBoundingClientRect(); menu({ clientX: r.left, clientY: r.bottom, target: e.currentTarget }); }}>
    <Icon name="more" size={20} />
  </button>
  <div class={["bubble", { big, media: visuals.length, many: visuals.length > 1, bare: visuals.length && !m.body && !others.length }]}>
    {#if visuals.length}
      <div class={["album", { single: visuals.length === 1 }]}>
        {#each visuals as f, i (f.id)}
          <Picture file={f} crop={visuals.length > 1} wide={i === 0 && visuals.length % 2 === 1} onopen={() => (ui.viewing = f)} />
        {/each}
      </div>
    {/if}
    {#each others as f (f.id)}
      <div class="file" data-file={f.id}>
        <button class="open" onclick={() => openFile(f)} title={canOpen(f) ? "Open" : "Save"}>
          <span class="badge">{badge(f)}</span>
          <span class="meta"><span class="name">{@render marked(f.name)}</span><span class="size">{formatSize(f.size)}</span></span>
        </button>
        {#if !op}<button class="icon-button" aria-label="Save {f.name}" onclick={() => save(f)}><Icon name="download" size={20} /></button>{/if}
      </div>
      {#if f.mime.startsWith("audio/") && !op}<audio controls preload="none" src={fileUrl(f)}></audio>{/if}
    {/each}
    <div class="text">
      {#if preview}<a class="preview" href={preview.url} title={preview.url} target="_blank" rel="noopener noreferrer" onclick={(e) => openLink(e, preview.url)}><strong>{@render marked(preview.title)}</strong>{#if preview.description}<span class="description">{@render marked(preview.description)}</span>{/if}<span class="site">{new URL(preview.url).hostname.replace(/^www\./, "")}</span></a>{:else}{#each parts as p}{#if p.kind === "link"}<a href={p.url} target="_blank" rel="noopener noreferrer" onclick={(e) => openLink(e, p.url)}>{@render marked(p.text)}</a>{:else if p.kind === "code"}<code>{@render marked(p.text)}</code>{:else if p.kind === "block"}<pre>{@render marked(p.text)}</pre>{:else}{@render marked(p.text)}{/if}{/each}{/if}<span class="stamp">
        {#if m.edited_at}<span>edited</span>{/if}<time datetime={new Date(m.created_at).toISOString()}>{time}</time>{#if op?.error}<span class="failed" title={op.error}><Icon name="alert" size={14} /></span>{:else if op}<span title="Waiting to be saved"><Icon name="clock" size={13} /></span>{:else}<span title="Saved"><Icon name="check" size={14} /></span>{/if}
      </span>
    </div>
    {#if op?.error}
      <div class="problem" role="alert">{op.error} <button onclick={() => retry(m.id)}>Try again</button></div>
    {/if}
  </div>
</article>

<style>
  article { display: flex; justify-content: flex-end; align-items: center; gap: 2px; padding: 2px 12px; }
  .bubble { position: relative; max-width: min(480px, 86%); min-width: 0; padding: 7px 11px; border-radius: 14px 14px 4px 14px; background: var(--note); overflow-wrap: anywhere; }
  .text { white-space: pre-wrap; }
  /* The site stays inline, so the time fits next to it. */
  .preview { color: inherit; text-decoration: none; }
  .preview strong, .description { display: -webkit-box; -webkit-box-orient: vertical; overflow: hidden; }
  .preview strong { -webkit-line-clamp: 2; line-clamp: 2; font-weight: 600; color: var(--link); }
  .preview:hover strong { text-decoration: underline; }
  .description { -webkit-line-clamp: 3; line-clamp: 3; margin-top: 2px; font-size: 15px; }
  .site { font-size: 13px; color: var(--quiet-on-note); }
  .media { overflow: hidden; }
  /* The picture decides the width and the caption wraps under it. */
  .media .text { width: 0; min-width: 100%; }
  .many { width: min(400px, 86%); }
  .media:not(.bare) .album { margin: -7px -11px 7px; width: calc(100% + 22px); max-width: none; }
  .stamp { float: right; display: inline-flex; align-items: center; gap: 4px; margin: 7px -3px -3px 12px; font-size: 12px; line-height: 16px; color: var(--quiet-on-note); white-space: nowrap; user-select: none; }
  .stamp > span { display: inline-flex; }
  .file ~ .text > .stamp:only-child { margin-top: 0; }
  .big { background: none; }
  .big .text { font-size: 48px; line-height: 1.15; text-align: right; }
  .big .stamp, .bare .stamp { padding: 1px 7px; border-radius: 10px; background: rgb(28 35 38 / 0.62); color: #fff; }
  .big .stamp { float: none; display: flex; width: fit-content; margin: 2px 0 0 auto; }
  .bare { padding: 0; background: none; }
  .bare .text { width: auto; min-width: 0; position: absolute; right: 8px; bottom: 7px; margin: 0; pointer-events: none; }
  .bare .stamp { margin: 0; }
  .album { display: grid; grid-template-columns: 1fr 1fr; gap: 2px; overflow: hidden; }
  .album.single { display: block; width: auto; }
  .bare .album { border-radius: 14px 14px 4px 14px; }
  code, pre { font: 14px/1.45 ui-monospace, "SF Mono", Menlo, Consolas, monospace; background: var(--note-code); border-radius: 5px; }
  code { padding: 1px 4px; }
  pre { margin: 4px 0; padding: 8px 10px; white-space: pre-wrap; }
  .file { display: flex; align-items: center; width: 300px; max-width: 100%; }
  .file .open { flex: 1; min-width: 0; display: flex; align-items: center; gap: 10px; padding: 4px 0; text-align: left; }
  .badge { flex: none; width: 46px; height: 46px; display: grid; place-items: center; border-radius: 10px; background: var(--marigold); color: var(--on-marigold); font-size: 13px; font-weight: 650; }
  .meta { min-width: 0; display: grid; }
  .name { font-weight: 550; overflow: hidden; text-overflow: ellipsis; display: -webkit-box; -webkit-line-clamp: 2; line-clamp: 2; -webkit-box-orient: vertical; }
  .size { font-size: 13px; color: var(--quiet-on-note); }
  audio { display: block; width: 300px; max-width: 100%; height: 40px; margin: 4px 0; }
  .failed { color: var(--danger); }
  .problem { clear: both; padding-top: 6px; font-size: 14px; color: var(--danger); }
  .problem button { text-decoration: underline; font-weight: 600; }
  .more { width: 32px; height: 32px; display: grid; place-items: center; border-radius: 50%; color: var(--quiet); opacity: 0; }
  .more:focus-visible { opacity: 1; }
  .selecting { cursor: pointer; user-select: none; }
  .selected { background: color-mix(in srgb, var(--marigold) 26%, transparent); }
  .flash { animation: flash 1.6s ease-out; }
  @keyframes flash { from { background: color-mix(in srgb, var(--marigold) 45%, transparent); } }
  @media (hover: hover) { article:hover .more { opacity: 1; } }
  @media (pointer: coarse) {
    .more { display: none; }
    article { -webkit-touch-callout: none; user-select: none; -webkit-user-select: none; }
  }
</style>
