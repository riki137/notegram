<script lang="ts">
  import { onMount, tick } from "svelte";
  import { blur, formatSize, isVideo, prepare, type Prepared } from "../lib/media";
  import { isTouch, nativeClipboardImage, onNativeFiles, pastedFiles, sharedContent } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { edit, send } from "../lib/sync";
  import { ui } from "../lib/ui.svelte";
  import Icon from "./Icon.svelte";

  let text = $state(localStorage.getItem("draft") ?? "");
  let staged = $state.raw<{ p: Prepared; url: string }[]>([]);
  let preparing = $state(0);
  let dragging = $state(false);
  let picker = $state(false);
  let input: HTMLTextAreaElement;
  let chooser: HTMLInputElement;
  let draft = "";

  const ready = $derived(!preparing && (!!text.trim() || staged.length > 0));

  $effect(() => {
    if (!ui.editing) localStorage.setItem("draft", text);
  });

  // Starting an edit sets the draft aside, and gives it back afterwards.
  let editingId = "";
  $effect(() => {
    const m = ui.editing;
    if (m && m.id !== editingId) {
      if (!editingId) draft = text;
      editingId = m.id;
      text = m.body;
      void tick().then(() => (input.focus(), input.setSelectionRange(text.length, text.length)));
    } else if (!m && editingId) {
      editingId = "";
      text = draft;
    }
  });

  async function add(files: File[]) {
    if (!files.length) return;
    ui.editing = null;
    preparing++;
    try {
      // One after another: decoding many photos at once can exhaust a phone's memory.
      for (const f of files) {
        const p = await prepare(f);
        staged = [...staged, { p, url: p.info.width && !(isVideo(p.info) && !p.thumb) ? URL.createObjectURL(p.thumb ?? f) : "" }];
      }
    } finally {
      preparing--;
    }
    if (!isTouch) input.focus();
  }

  function unstage(id: string) {
    staged = staged.filter((s) => {
      if (s.p.info.id === id) URL.revokeObjectURL(s.url);
      return s.p.info.id !== id;
    });
  }

  function submit() {
    const body = text.trim();
    if (ui.editing) {
      const m = ui.editing;
      if (body !== m.body && (body || m.files.length)) edit(m.id, body);
      ui.editing = null;
      return;
    }
    if (!ready) return;
    // Ten to an album, like a contact sheet. The text belongs to the first.
    const groups = [];
    for (let i = 0; i < staged.length; i += 10) groups.push(staged.slice(i, i + 10).map((s) => s.p));
    if (groups.length) groups.forEach((g, i) => send(i ? "" : body, g));
    else send(body);
    staged.forEach((s) => URL.revokeObjectURL(s.url));
    staged = [];
    text = "";
    picker = false;
    input.focus();
  }

  function onkeydown(e: KeyboardEvent) {
    if (e.isComposing) return;
    if (e.key === "Enter" && !e.shiftKey && (!isTouch || e.metaKey || e.ctrlKey)) {
      e.preventDefault();
      submit();
    } else if (e.key === "Escape" && ui.editing) {
      e.stopPropagation();
      ui.editing = null;
    } else if (e.key === "ArrowUp" && !text && !staged.length) {
      const last = store.visible.findLast((m) => m.body);
      if (last) (e.preventDefault(), (ui.editing = last));
    }
  }

  const elsewhere = () => !!document.querySelector("dialog[open]") || (document.activeElement !== input && document.activeElement?.matches("input, textarea"));

  function onpaste(e: ClipboardEvent) {
    if (!e.clipboardData || elsewhere()) return;
    const files = pastedFiles(e.clipboardData);
    if (files.length) {
      e.preventDefault();
      void add(files);
    } else if (!e.clipboardData.types.length) void nativeClipboardImage().then((f) => f && add([f]));
    else if (document.activeElement !== input) {
      e.preventDefault();
      insert(e.clipboardData.getData("text/plain"));
    }
  }

  function insert(s: string) {
    input.focus();
    // execCommand keeps the browser's undo history, which setting the value would erase.
    if (!document.execCommand("insertText", false, s)) input.setRangeText(s, input.selectionStart, input.selectionEnd, "end");
    text = input.value;
  }

  // Typing anywhere starts a note.
  function typeAnywhere(e: KeyboardEvent) {
    if (e.key.length !== 1 || e.metaKey || e.ctrlKey || e.altKey || elsewhere() || ui.menu || ui.selected.size) return;
    if (e.key === " " && document.activeElement?.matches("button, a, audio, video")) return;
    input.focus();
  }

  const carriesFiles = (e: DragEvent) => !!e.dataTransfer?.types.some((t) => t === "Files" || t === "text/plain" || t === "text/uri-list");
  function ondragover(e: DragEvent) {
    if (!carriesFiles(e) || document.querySelector("dialog[open]")) return;
    e.preventDefault();
    e.dataTransfer!.dropEffect = "copy";
    dragging = true;
  }
  function ondrop(e: DragEvent) {
    dragging = false;
    if (!e.dataTransfer || document.querySelector("dialog[open]")) return;
    e.preventDefault();
    const folders = [...e.dataTransfer.items].filter((i) => i.webkitGetAsEntry?.()?.isDirectory).length;
    const names = [...e.dataTransfer.items].filter((i) => i.kind === "file").map((i) => !i.webkitGetAsEntry?.()?.isDirectory);
    const files = [...e.dataTransfer.files].filter((_, i) => names[i] !== false);
    if (folders) ui.say("Folders can't be saved. Compress it into a ZIP file first.");
    if (files.length) void add(files);
    else if (!folders) insert(e.dataTransfer.getData("text/plain"));
  }

  onMount(() => {
    if (!isTouch) input.focus();
    void onNativeFiles(add, (over) => (dragging = over));
    void sharedContent().then((s) => {
      if (!s) return;
      if (s.text) text = text ? `${text}\n${s.text}` : s.text;
      void add(s.files);
    });
  });

  // The picker and its emoji list are only downloaded when first used.
  const emoji = (host: HTMLElement) => {
    void Promise.all([import("emoji-picker-element"), import("emoji-picker-element-data/en/emojibase/data.json?url")]).then(
      ([{ Picker }, { default: dataSource }]) => {
        const el = new Picker({ dataSource });
        el.addEventListener("emoji-click", (e) => insert(e.detail.unicode ?? ""));
        host.replaceChildren(el);
      },
    );
  };
</script>

<svelte:window {onpaste} onkeydown={typeAnywhere} />
<svelte:document {ondragover} {ondrop} ondragleave={(e) => !e.relatedTarget && (dragging = false)} />

{#if dragging}<div class="drop"><p>Drop to save</p></div>{/if}

<footer>
  <div class="column">
    {#if ui.editing}
      <div class="editing">
        <Icon name="edit" size={20} />
        <span>Editing: {ui.editing.body.slice(0, 120)}</span>
        <button class="icon-button" aria-label="Cancel editing" onclick={() => (ui.editing = null)}><Icon name="close" size={20} /></button>
      </div>
    {/if}
    {#if staged.length || preparing}
      <ul>
        {#each staged as { p, url } (p.info.id)}
          <li title={p.info.name}>
            {#if url}<img src={url} alt="" style:background-image="url({blur(p.info.thumbhash)})" />{:else}<span class="name">{p.info.name}</span><span class="size">{formatSize(p.info.size)}</span>{/if}
            <button aria-label="Remove {p.info.name}" onclick={() => unstage(p.info.id)}><Icon name="close" size={14} /></button>
          </li>
        {/each}
        {#if preparing}<li class="wait">Reading…</li>{/if}
      </ul>
    {/if}
    <div class="row">
      <button class="icon-button" aria-label="Add files" onclick={() => chooser.click()}><Icon name="attach" /></button>
      <input bind:this={chooser} type="file" multiple hidden onchange={() => (add([...chooser.files!]), (chooser.value = ""))} />
      <textarea bind:this={input} bind:value={text} rows="1" placeholder={staged.length ? "Add a caption" : "Write a note"} aria-label="Note" enterkeyhint={isTouch ? "enter" : "send"} {onkeydown}></textarea>
      {#if !isTouch}
        <button class="icon-button" aria-label="Emoji" aria-expanded={picker} onclick={() => (picker = !picker)}><Icon name="emoji" /></button>
        {#if picker}<div class="picker" {@attach emoji}></div>{/if}
      {/if}
      <!-- mousedown would move the focus and close the phone's keyboard -->
      <button class="send" aria-label={ui.editing ? "Save changes" : "Save"} disabled={ui.editing ? !text.trim() && !ui.editing.files.length : !ready} onmousedown={(e) => e.preventDefault()} onclick={submit}>
        <Icon name={ui.editing ? "check" : "send"} />
      </button>
    </div>
  </div>
</footer>

<style>
  footer { flex: none; background: var(--bar); padding-bottom: env(safe-area-inset-bottom); position: relative; }
  :global(.keyboard) footer { padding-bottom: 0; }
  .column { max-width: 760px; margin: 0 auto; }
  .row { display: flex; align-items: flex-end; padding: 5px 6px; position: relative; }
  textarea { flex: 1; min-width: 0; min-height: 44px; max-height: min(40vh, 320px); padding: 11px 4px; border: 0; outline: 0; background: none; resize: none; field-sizing: content; line-height: 22px; }
  textarea::placeholder { color: var(--quiet); }
  .send { flex: none; width: 44px; height: 44px; display: grid; place-items: center; border-radius: 50%; background: var(--marigold); color: var(--on-marigold); transition: background 0.12s; }
  .send:disabled { background: none; color: var(--quiet); cursor: default; }
  .editing { display: flex; align-items: center; gap: 10px; padding: 4px 6px 0 17px; color: var(--link); font-size: 15px; }
  .editing span { flex: 1; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
  ul { display: flex; gap: 8px; margin: 0; padding: 10px 12px 2px; list-style: none; overflow-x: auto; }
  li { position: relative; flex: none; width: 84px; height: 84px; padding: 8px; border-radius: 10px; background: var(--field); font-size: 12px; line-height: 1.25; overflow: hidden; display: flex; flex-direction: column; justify-content: flex-end; }
  li img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; background-size: cover; }
  li .name { overflow: hidden; overflow-wrap: anywhere; max-height: 3.75em; }
  li .size, .wait { color: var(--quiet); }
  li button { position: absolute; top: 4px; right: 4px; width: 24px; height: 24px; display: grid; place-items: center; border-radius: 50%; background: rgb(28 35 38 / 0.7); color: #fff; }
  .picker { position: absolute; right: 8px; bottom: calc(100% + 8px); z-index: 5; border-radius: 12px; overflow: hidden; box-shadow: 0 4px 24px rgb(0 0 0 / 0.25); min-height: 400px; min-width: 340px; background: var(--bar); }
  .picker :global(emoji-picker) { --background: var(--bar); --border-color: var(--line); --border-size: 0; --input-font-color: var(--ink); --indicator-color: var(--marigold); --outline-color: var(--link); height: 400px; }
  .drop { position: fixed; inset: 0; z-index: 20; display: grid; place-items: center; background: color-mix(in srgb, var(--marigold) 88%, transparent); color: var(--on-marigold); pointer-events: none; }
  .drop p { font-size: 28px; font-weight: 650; }
</style>
