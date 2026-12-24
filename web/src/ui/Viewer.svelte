<script lang="ts">
  import { blur, isVideo, loadFile, loadThumb } from "../lib/media";
  import { play, save } from "../lib/platform";
  import type { FileInfo } from "../lib/types";
  import { ui } from "../lib/ui.svelte";
  import Icon from "./Icon.svelte";

  let { files }: { files: FileInfo[] } = $props();

  const f = $derived(ui.viewing!);
  const at = $derived(files.findIndex((x) => x.id === f.id));
  let zoomed = $state(false);

  function go(step: number) {
    const next = files[at + step];
    if (next && at >= 0) (ui.viewing = next), (zoomed = false);
  }
  const show = (d: HTMLDialogElement) => d.showModal();

  /** As large as the picture, so that nothing moves when the picture takes its place. */
  const empty = (f: FileInfo) => `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" width="${f.width}" height="${f.height}"/>`)}`;

  /** The thumbnail is in the background until the original is here. */
  const picture = (f: FileInfo) => (img: HTMLImageElement) => {
    const urls: string[] = [];
    let gone = false;
    const use = (blob: Blob) => {
      if (gone) throw new Error("closed");
      urls.push(URL.createObjectURL(blob));
      return urls.at(-1)!;
    };
    const small = f.has_thumb ? loadThumb(f).then(use) : Promise.resolve(blur(f.thumbhash));
    small.then((url) => (img.style.backgroundImage = `url("${url}")`), () => {});
    loadFile(f).then((b) => (img.src = use(b)), () => {});
    // Not every browser can show every format, HEIC for example. The thumbnail always works.
    img.onerror = () => f.has_thumb && void small.then((url) => (img.src = url), () => {});
    return () => ((gone = true), urls.forEach((u) => URL.revokeObjectURL(u)));
  };

  let start: Touch | undefined;
  function ontouchend(e: TouchEvent) {
    if (!start || zoomed || (window.visualViewport?.scale ?? 1) > 1.05) return;
    const dx = e.changedTouches[0].clientX - start.clientX;
    const dy = e.changedTouches[0].clientY - start.clientY;
    if (Math.abs(dx) > 60 && Math.abs(dx) > 2 * Math.abs(dy)) go(dx < 0 ? 1 : -1);
    else if (dy > 90 && dy > 2 * Math.abs(dx)) ui.viewing = null;
  }
</script>

<dialog
  aria-label={f.name}
  {@attach show}
  onclose={() => (ui.viewing = null)}
  onkeydown={(e) => (e.key === "ArrowLeft" ? go(-1) : e.key === "ArrowRight" && go(1))}
  ontouchstart={(e) => (start = e.touches.length === 1 ? e.touches[0] : undefined)}
  {ontouchend}
>
  <div class="bar">
    <span>{f.name}</span>
    <button class="icon-button" aria-label="Save file" onclick={() => save(f)}><Icon name="download" /></button>
    <button class="icon-button" aria-label="Close" onclick={() => (ui.viewing = null)}><Icon name="close" /></button>
  </div>
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
  <div class={["stage", { zoomed }]} onclick={(e) => e.target === e.currentTarget && (ui.viewing = null)}>
    {#key f.id}
      {#if isVideo(f)}
        <!-- svelte-ignore a11y_media_has_caption, a11y_autoplay -->
        <video {@attach play(f)} poster={blur(f.thumbhash) || undefined} controls autoplay playsinline></video>
      {:else}
        <!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
        <img src={empty(f)} alt={f.name} {@attach picture(f)} ondblclick={() => (zoomed = !zoomed)} />
      {/if}
    {/key}
  </div>
  {#if at > 0}<button class="icon-button side" style:left="8px" aria-label="Previous" onclick={() => go(-1)}><Icon name="back" /></button>{/if}
  {#if at >= 0 && at < files.length - 1}<button class="icon-button side next" style:right="8px" aria-label="Next" onclick={() => go(1)}><Icon name="back" /></button>{/if}
</dialog>

<style>
  dialog { width: 100%; height: 100%; max-width: none; max-height: none; margin: 0; padding: 0; border: 0; background: #0b0e0f; color: #fff; overflow: hidden; }
  dialog[open] { display: flex; flex-direction: column; }
  .bar { flex: none; display: flex; align-items: center; padding: env(safe-area-inset-top) 6px 0 16px; }
  .bar span { flex: 1; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; font-size: 15px; }
  .icon-button { color: #fff; }
  .icon-button:hover { background: rgb(255 255 255 / 0.15); color: #fff; }
  .stage { flex: 1; min-height: 0; display: flex; padding-bottom: env(safe-area-inset-bottom); }
  .stage.zoomed { overflow: auto; }
  img, video { margin: auto; max-width: 100%; max-height: 100%; object-fit: contain; }
  img { width: auto; height: auto; background-size: cover; cursor: zoom-in; }
  .zoomed img { max-width: none; max-height: none; cursor: zoom-out; }
  video { width: 100%; height: 100%; }
  .side { position: absolute; top: 50%; translate: 0 -50%; background: rgb(28 35 38 / 0.6); }
  .next { rotate: 180deg; }
  @media (pointer: coarse) { .side { display: none; } }
</style>
